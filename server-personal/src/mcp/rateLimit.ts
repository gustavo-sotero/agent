import { RateLimiter } from "../shared/rateLimit";

export const MCP_RATE_LIMIT = 120;
export const MCP_RATE_WINDOW_MS = 60_000;

export const mcpRateLimiter = new RateLimiter(MCP_RATE_LIMIT, MCP_RATE_WINDOW_MS);

export function resetMcpRateLimit(): void {
  mcpRateLimiter.reset();
}
