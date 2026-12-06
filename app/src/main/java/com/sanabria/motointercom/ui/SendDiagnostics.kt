package com.sanabria.motointercom.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.sanabria.motointercom.R
import com.sanabria.motointercom.engine.Diagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SendDiagnostics(deviceId: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var expanded by rememberSaveable { mutableStateOf(false) }
    var link by remember { mutableStateOf("") }
    var status by rememberSaveable { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    if (!expanded) {
        OutlinedButton(onClick = { expanded = true }) { Text(stringResource(R.string.send_diagnostics)) }
        return
    }
    Text(stringResource(R.string.diagnostics_description))
    OutlinedTextField(
        value = link,
        onValueChange = { link = it.take(2048); status = "" },
        label = { Text(stringResource(R.string.diagnostics_link)) },
        modifier = Modifier.fillMaxWidth(),
        enabled = !sending,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
    )
    OutlinedButton(enabled = !sending && link.isNotBlank(), onClick = {
        val endpoint = Diagnostics.endpoint(link)
        if (endpoint == null) {
            status = context.getString(R.string.diagnostics_invalid_link)
        } else {
            scope.launch {
                sending = true
                status = ""
                try {
                    val report = withContext(Dispatchers.IO) {
                        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
                        Diagnostics.send(endpoint, version, deviceId)
                    }
                    status = context.getString(R.string.diagnostics_sent, report)
                    link = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    status = context.getString(R.string.diagnostics_failed)
                } finally {
                    sending = false
                }
            }
        }
    }) { Text(stringResource(if (sending) R.string.diagnostics_sending else R.string.send_diagnostics)) }
    if (status.isNotEmpty()) Text(status)
}
