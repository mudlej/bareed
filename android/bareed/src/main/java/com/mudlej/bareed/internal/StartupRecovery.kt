package com.mudlej.bareed.internal

internal object StartupRecovery {
    fun run(
        store: ReportStore,
        now: () -> Long = System::currentTimeMillis,
        schedule: () -> Unit = {},
        showWhenForeground: (String) -> Unit = {},
    ) {
        try {
            store.sweep()
            val decision = StartupTriage.decide(store.pending(), store.approved(), now())
            for (id in decision.discard) {
                store.discardPending(id)
            }
            if (decision.send) {
                schedule()
            }
            val ask = decision.ask
            if (ask != null) {
                showWhenForeground(ask)
            }
        } catch (_: Throwable) {
        }
    }
}
