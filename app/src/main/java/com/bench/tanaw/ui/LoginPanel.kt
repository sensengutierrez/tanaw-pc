package com.bench.tanaw.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.bench.tanaw.net.LoginPrompt

/** What is wrong with a new account, or null when it can be sent to the PC. */
fun loginProblem(setup: Boolean, user: String, pass: String, again: String): String? = when {
    !setup -> if (user.isBlank() || pass.isEmpty()) "empty" else null
    user.trim().length !in 3..32 || pass.length !in 8..128 -> "invalid"
    pass != again -> "mismatch"
    else -> null
}

private fun loginError(code: String): String = when (code) {
    "" -> ""
    "bad" -> tr("Mali ang username o password.", "Wrong username or password.")
    "locked" -> tr("Masyadong maraming maling subok. Maghintay ng 5 minuto.", "Too many wrong attempts. Wait 5 minutes.")
    "expired" -> tr("Kailangan mong mag-login ulit.", "Please log in again.")
    "exists" -> tr("May login na ang PC na ito. Mag-login na lang.", "This PC already has a login. Please log in.")
    "invalid" -> tr("Username: 3–32 na letra. Password: 8 pataas.", "Username: 3–32 characters. Password: 8 or more.")
    "mismatch" -> tr("Hindi magkapareho ang password.", "The passwords don't match.")
    "empty" -> tr("Ilagay ang username at password.", "Enter the username and password.")
    else -> tr("Hindi na-save sa PC ang login. Subukan ulit.", "The PC could not save the login. Try again.")
}

/** Full-screen login shown before anything from the PC is visible. */
@Composable
fun LoginPanel(
    prompt: LoginPrompt,
    pcName: String,
    busy: Boolean,
    onSubmit: (user: String, pass: String) -> Unit,
    onCancel: () -> Unit,
) {
    val setup = prompt.setup
    var user by rememberSaveable { mutableStateOf("") }
    // Passwords are deliberately not saveable, and are cleared on every new prompt.
    var pass by remember(prompt) { mutableStateOf("") }
    var again by remember(prompt) { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var problem by remember(prompt) { mutableStateOf(prompt.error) }
    val hide: VisualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation()

    fun submit() {
        if (busy) return
        problem = loginProblem(setup, user, pass, again) ?: ""
        if (problem.isEmpty()) onSubmit(user.trim(), pass)
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Column(Modifier.widthIn(max = 380.dp)) {
                Logo(size = 48.dp)
                Spacer(Modifier.height(12.dp))
                Text(
                    if (setup) tr("Gumawa ng login", "Create a login") else tr("Mag-login", "Log in"),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    if (setup) tr("Wala pang login ang $pcName. Ito ang hihingin sa bawat bagong phone o browser.",
                        "$pcName has no login yet. Every new phone or browser will be asked for it.")
                    else tr("Ilagay ang login ng $pcName.", "Enter the login for $pcName."),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = user, onValueChange = { user = it.take(32) }, singleLine = true,
                    label = { Text(tr("Username", "Username")) }, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Next,
                    ),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = pass, onValueChange = { pass = it.take(128) }, singleLine = true,
                    label = { Text(tr("Password ng account", "Account password")) }, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = hide,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password, imeAction = if (setup) ImeAction.Next else ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
                if (setup) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = again, onValueChange = { again = it.take(128) }, singleLine = true,
                        label = { Text(tr("Ulitin ang password", "Repeat the password")) }, modifier = Modifier.fillMaxWidth(),
                        visualTransformation = hide,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submit() }),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = show, onCheckedChange = { show = it })
                    Text(tr("Ipakita ang password", "Show password"))
                }
                if (problem.isNotEmpty()) {
                    Text(loginError(problem), color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(12.dp))
                Button(onClick = { submit() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (busy) tr("Sinusuri…", "Checking…")
                        else if (setup) tr("Gawin ang login", "Create login") else tr("Mag-login", "Log in"),
                    )
                }
                TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(tr("Bumalik", "Back")) }
            }
        }
    }
}
