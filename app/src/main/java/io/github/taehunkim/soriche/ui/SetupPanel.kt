package io.github.taehunkim.soriche.ui

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import io.github.taehunkim.ondolsaem.sdk.OndolSaem
import io.github.taehunkim.ondolsaem.sdk.HostUnavailableException
import io.github.taehunkim.soriche.Mutate
import io.github.taehunkim.soriche.R
import io.github.taehunkim.soriche.SoricheApp
import io.github.taehunkim.soriche.rules.DecisionIssue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

@Composable
internal fun SetupPanel(app: SoricheApp, connected: Boolean, access: () -> Unit, notifications: () -> Unit,
                        host: () -> Unit, mutate: Mutate, finish: () -> Unit) {
    Form {
        Heading(R.string.setup_title)
        Text(stringResource(R.string.setup_intro))
        LanguagePicker()
        Heading(R.string.access)
        Text(stringResource(if (connected) R.string.access_yes else R.string.access_no))
        OutlinedButton(onClick = access) { Text(stringResource(R.string.access)) }
        Text(stringResource(R.string.setup_notifications))
        OutlinedButton(onClick = notifications) { Text(stringResource(R.string.permission)) }
        HostSetup(app, host, mutate, showDecisionTest = false)
        BatterySetup()
        Heading(R.string.managed)
        Text(stringResource(R.string.setup_managed))
        Button(onClick = finish) { Text(stringResource(R.string.setup_finish)) }
    }
}

@Composable
internal fun LanguagePicker() {
    var selected by remember { mutableStateOf(AppCompatDelegate.getApplicationLocales().get(0)?.language.orEmpty()) }
    val languages = listOf("" to R.string.language_system, "en" to R.string.language_english, "ko" to R.string.language_korean)
    Choice(stringResource(R.string.language), stringResource(languages.firstOrNull { it.first == selected }?.second
        ?: R.string.language_system), languages.map { (tag, label) -> tag to stringResource(label) }) { tag ->
        selected = tag
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
    }
}

@Composable
internal fun HostSetup(app: SoricheApp, open: () -> Unit, mutate: Mutate, showDecisionTest: Boolean = true) {
    var status by remember {
        mutableIntStateOf(if (app.client.isInstalled()) R.string.setup_host_hint else R.string.setup_host_missing)
    }
    Heading(R.string.setup_host)
    Text(stringResource(status))
    var testing by remember { mutableStateOf(false) }
    var testedModel by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<DecisionIssue?>(null) }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(onClick = open) { Text(stringResource(R.string.host)) }
        TextButton(onClick = {
            mutate {
                status = try {
                    withTimeout(8_000) {
                        val decision = app.client.activeModel(OndolSaem.Categories.DECISION)
                        val llm = app.client.activeModel(OndolSaem.Categories.LLM)
                        when {
                            decision?.ready == true && llm?.ready == true -> R.string.host_yes
                            decision?.ready != true && llm?.ready != true -> R.string.setup_models_missing
                            decision?.ready != true -> R.string.setup_decision_missing
                            else -> R.string.setup_chat_missing
                        }
                    }
                } catch (_: TimeoutCancellationException) { R.string.host_no }
                catch (e: HostUnavailableException) {
                    when (e.reason) {
                        HostUnavailableException.Reason.NOT_INSTALLED -> R.string.setup_host_missing
                        HostUnavailableException.Reason.NOT_APPROVED -> R.string.setup_approve
                        else -> R.string.host_no
                    }
                }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { R.string.host_no }
            }
        }) { Text(stringResource(R.string.host_check)) }
    }
    if (!showDecisionTest) return
    OutlinedButton(enabled = !testing, onClick = {
        mutate {
            testing = true
            testedModel = null
            failure = null
            try { testedModel = app.testDecision() }
            catch (e: TimeoutCancellationException) { failure = DecisionIssue.from(e) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failure = DecisionIssue.from(e) }
            finally { testing = false }
        }
    }) { Text(stringResource(if (testing) R.string.decision_testing else R.string.decision_test)) }
    testedModel?.let { Text(stringResource(R.string.decision_test_ok, it)) }
    failure?.let { Text(stringResource(it.label)) }
}
