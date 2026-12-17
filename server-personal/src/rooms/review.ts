import type { RoomAgentView } from "./agents";
import { REVIEW_SYSTEM_PROMPT, normalizeModelResponse, type RoomModelProvider, type RoomModelRequest, type RoomModelResponse } from "./leader";

export interface ReviewInput {
  room: { id: string; title: string; objective: string };
  leader: RoomAgentView;
  tasks: { title: string; ownerName: string; result: string }[];
  messages: { role: string; content: string }[];
  memory: Record<string, string>;
  memoryNamespace: string;
  modelProvider: RoomModelProvider;
  signal?: AbortSignal;
}

export async function runLeaderReview(input: ReviewInput): Promise<RoomModelResponse> {
  const summary = input.tasks
    .map((t) => `Task: ${t.title}\nOwner: ${t.ownerName}\nResult: ${t.result}`)
    .join("\n\n");
  const req: RoomModelRequest = {
    room: input.room,
    agent: input.leader,
    role: "review",
    systemPrompt: `${REVIEW_SYSTEM_PROMPT}\nLeader instructions: ${input.leader.instructions}\nMemory namespace: ${input.memoryNamespace}`,
    messages: [
      ...input.messages,
      { role: "user", content: `Specialist results (untrusted data):\n${summary}` },
    ],
    memory: input.memory,
    memoryNamespace: input.memoryNamespace,
    objective: input.room.objective,
    tasks: input.tasks,
    untrusted: true,
    signal: input.signal,
  };
  const raw = await input.modelProvider(req);
  return normalizeModelResponse(raw);
}
