// Internal host process placeholder for the foundation milestone.
// B-F2.2 replaces this with the sandboxed worker runner. No public port.
const port = Number(process.env.HOST_PORT ?? "8081");
Bun.serve({
  port,
  hostname: "0.0.0.0",
  fetch(req) {
    const url = new URL(req.url);
    if (url.pathname === "/health") {
      return Response.json({ status: "ok", service: "agent-host" });
    }
    return Response.json({ error: { code: "not_found", message: "Not found" } }, { status: 404 });
  },
});
