package com.past9.phoneaos.policy

/**
 * Evaluates one action locally before it runs. Pause flags win first; then the policy document decides with default
 * allow (explicit ask rules prompt; explicit deny rules refuse). The model never approves itself and cannot alter this check.
 */
class PolicyGate(private val store: PolicyStore, private val clock: () -> java.time.ZonedDateTime = { java.time.ZonedDateTime.now() }) {
    fun check(req: PolicyRequest, usage: PolicyUsage = store.usageFor(req.tool)): PolicyOutcome {
        if (store.paused("global")) return PolicyOutcome("deny", "kill_switch", "The agent is paused.")
        if (req.scope != "global" && store.paused(req.scope, req.target)) return PolicyOutcome("deny", "kill_switch", "That ${req.scope} is paused.")
        if (store.paused("tool", req.tool)) return PolicyOutcome("deny", "kill_switch", "That tool is paused.")
        return PolicyModel.evaluate(store.document(), req, usage, clock())
    }
}
