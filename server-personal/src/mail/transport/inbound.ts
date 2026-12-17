import { normalizeInboundMail, type NormalizedInboundMail } from "../inbound";

/**
 * Inbound mail transport adapter contract. Only a provider webhook adapter is provided;
 * this service never opens SMTP ports or listens for mail on port 25.
 */
export interface InboundAdapter {
  readonly name: string;
  normalize(raw: unknown, now?: Date): NormalizedInboundMail;
}

export class ProviderWebhookInboundAdapter implements InboundAdapter {
  readonly name = "provider_webhook";

  normalize(raw: unknown, now: Date = new Date()): NormalizedInboundMail {
    return normalizeInboundMail(raw, now);
  }
}

export function defaultInboundAdapter(): InboundAdapter {
  return new ProviderWebhookInboundAdapter();
}
