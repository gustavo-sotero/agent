package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.AgentSheet
import com.past9.phoneaos.ui.ChoiceCard
import com.past9.phoneaos.ui.SheetHead

/**
 * E4: one question, one sheet. The five to seven forms live here with the same explanation the cards carried, so the
 * editor itself only states which form was chosen.
 */
@Composable
fun RoutineWhenSheet(
    current: String,
    nightly: Boolean,
    watch: Boolean,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val kinds = buildList {
        if (nightly) add(Triple("nightly", stringResource(R.string.routines_kind_nightly), stringResource(R.string.routines_kind_nightly_sub)))
        if (watch) add(Triple("watch", stringResource(R.string.routines_kind_watch), stringResource(R.string.routines_kind_watch_sub)))
        add(Triple("daily", stringResource(R.string.routines_kind_daily), stringResource(R.string.routines_kind_daily_sub)))
        add(Triple("weekly", stringResource(R.string.routines_kind_weekly), stringResource(R.string.routines_kind_weekly_sub)))
        add(Triple("at", stringResource(R.string.routines_kind_at), stringResource(R.string.routines_kind_at_sub)))
        add(Triple("interval", stringResource(R.string.routines_kind_interval), stringResource(R.string.routines_kind_interval_sub)))
        add(Triple("email", stringResource(R.string.routines_kind_email), stringResource(R.string.routines_kind_email_sub)))
    }
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            SheetHead(kindIcon(current), stringResource(R.string.routines_when), stringResource(R.string.routines_when))
            Spacer(Modifier.height(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                kinds.forEach { (k, title, line) ->
                    ChoiceCard(kindIcon(k), title, line, current == k, { onPick(k) }, Modifier.fillMaxWidth())
                }
            }
        }
    }
}
