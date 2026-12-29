package com.past9.phoneaos.policy

/**
 * Evaluates one action locally before it runs. Pause flags win first; then the policy document decides with default
 * deny (unknown/external goes through ask). The model never approves itself and cannot alter this check.
 */
class PolicyGate(private val store: PolicyStore, private val clock: () -> java.time.ZonedDateTime = { java.time.ZonedDateTime.now() }) {
    fun check(req: PolicyRequest, usage: PolicyUsage = store.usageFor(req.tool), globalUsage: PolicyUsage = usage): PolicyOutcome {
        if (store.paused("global")) return PolicyOutcome("deny", "kill_switch", "The agent is paused.")
        if (req.scope != "global" && store.paused(req.scope, req.target)) return PolicyOutcome("deny", "kill_switch", "That ${req.scope} is paused.")
        if (store.paused("tool", req.tool)) return PolicyOutcome("deny", "kill_switch", "That tool is paused.")
        val doc = when (val parsed = PolicyModel.parse(store.rawJson())) {
            is PolicyModel.Parsed.Invalid -> return PolicyOutcome("deny", "invalid_policy", "The autonomy policy could not be read; the action was refused. ${parsed.code}: ${parsed.message}")
            is PolicyModel.Parsed.Ok -> parsed.doc
        }
        return PolicyModel.evaluate(doc, req, usage, clock(), globalUsage)
    }
}
