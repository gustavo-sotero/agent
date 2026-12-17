import type { RoomAgentView } from "./agents";
import { SPECIALIST_SYSTEM_PROMPT, normalizeModelResponse, type RoomModelProvider, type RoomModelRequest, type RoomModelResponse } from "./leader";

export interface SpecialistRunInput {
  room: { id: string; title: string; objective: string };
  agent: RoomAgentView;
  task: { title: string; description: string };
  messages: { role: string; content: string }[];
  memory: Record<string, string>;
  memoryNamespace: string;
  modelProvider: RoomModelProvider;
  signal?: AbortSignal;
}

export async function runSpecialist(input: SpecialistRunInput): Promise<RoomModelResponse> {
  const req: RoomModelRequest = {
    room: input.room,
    agent: input.agent,
    role: "specialist",
    systemPrompt: `${SPECIALIST_SYSTEM_PROMPT}\nRole: ${input.agent.role}. Instructions: ${input.agent.instructions}\nMemory namespace: ${input.memoryNamespace}`,
    messages: [
      ...input.messages,
      { role: "user", content: `Assigned task: ${input.task.title}\n${input.task.description}` },
    ],
    memory: input.memory,
    memoryNamespace: input.memoryNamespace,
    objective: input.room.objective,
    task: input.task,
    untrusted: true,
    signal: input.signal,
  };
  const raw = await input.modelProvider(req);
  return normalizeModelResponse(raw);
}
