export interface RedactionResult {
  redacted: string;
  count: number;
  kinds: string[];
}

const PATTERNS: { kind: string; re: RegExp }[] = [
  { kind: "ssn", re: /\b\d{3}-\d{2}-\d{4}\b/g },
  { kind: "card", re: /\b(?:\d[ -]?){13,19}\b/g },
  { kind: "api_key", re: /\b(?:sk|pk|rk|ghp|gho|AKIA|AIza)[A-Za-z0-9_\-]{10,}\b/g },
  { kind: "password_assignment", re: /\b(?:password|passwd|pwd|senha|secret|token|api[_-]?key)\s*[:=]\s*([^\s,;]{4,})/gi },
  { kind: "iban", re: /\b[A-Z]{2}\d{2}[A-Z0-9]{11,30}\b/g },
  { kind: "cvv", re: /\b(?:cvv|cvc|security\s+code)\s*[:=]?\s*\d{3,4}\b/gi },
  { kind: "email_private", re: /\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b/g },
];

function luhnValid(digits: string): boolean {
  const nums = digits.replace(/\D/g, "");
  if (nums.length < 13 || nums.length > 19) return false;
  let sum = 0;
  let alt = false;
  for (let i = nums.length - 1; i >= 0; i--) {
    let n = Number(nums[i]);
    if (alt) {
      n *= 2;
      if (n > 9) n -= 9;
    }
    sum += n;
    alt = !alt;
  }
  return sum % 10 === 0;
}

/**
 * Redacts sensitive topics from meeting text BEFORE any model call or logging.
 * Deterministic and conservative; the original transcript stays encrypted if retained.
 */
export function redactSensitiveText(input: string, extraTerms: string[] = []): RedactionResult {
  let text = String(input ?? "");
  let count = 0;
  const kinds = new Set<string>();
  for (const term of extraTerms) {
    if (!term || term.length < 3) continue;
    const escaped = term.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
    const re = new RegExp(escaped, "gi");
    if (re.test(text)) {
      text = text.replace(re, () => {
        count += 1;
        return "[REDACTED]";
      });
      kinds.add("sensitive_term");
    }
  }
  for (const { kind, re } of PATTERNS) {
    text = text.replace(re, (match) => {
      if (kind === "card") {
        // Only redact digit groups that look like card/PAN numbers (13+ digits or grouped 4x4).
        const digits = match.replace(/\D/g, "");
        if (digits.length < 13) return match;
        if (!(luhnValid(digits) || /^\d{4}[ -]\d{4}[ -]\d{4}[ -]\d{4}$/.test(match.trim()))) return match;
      }
      count += 1;
      kinds.add(kind);
      return "[REDACTED]";
    });
  }
  return { redacted: text, count, kinds: [...kinds] };
}

export function containsSensitivePattern(text: string): boolean {
  return redactSensitiveText(text).count > 0;
}
