package com.phishguard.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.Identity
import com.phishguard.app.data.Message
import com.phishguard.app.data.RiskLevel
import com.phishguard.app.data.Source
import com.phishguard.app.gmail.GmailAuth
import com.phishguard.app.ml.Scanner
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private enum class Tab(val title: String, val icon: ImageVector) {
    HOME("Home", Icons.Default.Shield), SMS("SMS", Icons.Default.Sms),
    EMAIL("Email", Icons.Default.Email), SETTINGS("Settings", Icons.Default.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(vm: MainViewModel, act: MainActivity) {
    var tab by remember { mutableStateOf(Tab.HOME) }
    var openKey by act.openKey
    val busy by vm.busy.collectAsState()
    val toast by vm.toast.collectAsState()
    var permTick by remember { mutableIntStateOf(0) }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permTick++
        if (act.has(android.Manifest.permission.READ_SMS) && vm.sms.value.isEmpty()) vm.scanSmsInbox()
    }
    LaunchedEffect(Unit) {
        if (act.neededPermissions().any { !act.has(it) }) permLauncher.launch(act.neededPermissions())
        else if (vm.sms.value.isEmpty()) vm.scanSmsInbox()
    }
    LaunchedEffect(toast) { toast?.let { act.toast(it); vm.toastShown() } }

    val open = openKey?.let { vm.get(it) }
    if (open != null) {
        BackHandler { openKey = null }
        DetailScreen(vm, open) { openKey = null }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("PhishGuard") }, actions = {
                if (busy != null) {
                    Text(busy!!, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(8.dp))
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                }
            })
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(selected = tab == t, onClick = { tab = t },
                        icon = { Icon(t.icon, null) }, label = { Text(t.title) })
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            key(permTick) {
                when (tab) {
                    Tab.HOME -> HomeScreen(vm, act) { openKey = it }
                    Tab.SMS -> MessageListScreen(vm, Source.SMS, act) { openKey = it }
                    Tab.EMAIL -> MessageListScreen(vm, Source.EMAIL, act) { openKey = it }
                    Tab.SETTINGS -> SettingsScreen(vm, act) { permLauncher.launch(act.neededPermissions()) }
                }
            }
        }
    }
}

@Composable
private fun HomeScreen(vm: MainViewModel, act: MainActivity, open: (String) -> Unit) {
    val sms by vm.sms.collectAsState()
    val email by vm.email.collectAsState()
    vm.threshold.collectAsState().value
    val threats = (sms + email).filter { vm.settings.level(it.score, it.userLabel) == RiskLevel.THREAT }
        .sortedByDescending { it.timestamp }
    val smsOk = act.has(android.Manifest.permission.RECEIVE_SMS)
    val gmail by vm.gmailAccount.collectAsState()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = if (threats.isEmpty()) SafeGreen.copy(.12f) else ThreatRed.copy(.12f))) {
                Column(Modifier.padding(16.dp).fillMaxWidth()) {
                    Icon(if (threats.isEmpty()) Icons.Default.VerifiedUser else Icons.Default.GppMaybe, null,
                        tint = if (threats.isEmpty()) SafeGreen else ThreatRed, modifier = Modifier.size(40.dp))
                    Text(if (threats.isEmpty()) "No threats found" else "${threats.size} threat(s) found",
                        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("Scanned ${sms.size} SMS and ${email.size} emails. You are notified only when a message looks like phishing.",
                        style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    StatusLine(smsOk, if (smsOk) "SMS protection on" else "SMS protection off (permission needed)")
                    StatusLine(gmail != null, if (gmail != null) "Gmail protection on ($gmail)" else "Gmail not connected (Email tab)")
                }
            }
        }
        item { CheckTextCard(vm, act) }
        if (threats.isNotEmpty()) {
            item { Text("Recent threats", style = MaterialTheme.typography.titleMedium) }
            items(threats.take(30), key = { it.key }) { MessageRow(vm, it) { open(it.key) } }
        }
    }
}

@Composable
private fun StatusLine(ok: Boolean, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (ok) Icons.Default.CheckCircle else Icons.Default.ErrorOutline, null,
            tint = if (ok) SafeGreen else SuspiciousAmber, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp)); Text(text, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun CheckTextCard(vm: MainViewModel, act: MainActivity) {
    var shared by act.sharedText
    var text by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<Scanner.Scan?>(null) }
    LaunchedEffect(shared) { shared?.let { text = it; shared = null; vm.checkText(it) { r -> result = r } } }
    Card {
        Column(Modifier.padding(16.dp)) {
            Text("Check any message", style = MaterialTheme.typography.titleMedium)
            Text("Paste a suspicious message, or share text to PhishGuard from any app.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(text, { text = it; result = null }, Modifier.fillMaxWidth().padding(top = 8.dp), minLines = 3, maxLines = 8)
            Button({ vm.checkText(text) { result = it } }, enabled = text.isNotBlank(), modifier = Modifier.padding(top = 8.dp)) { Text("Check") }
            result?.let { r ->
                val lvl = vm.settings.level(r.probability)
                Spacer(Modifier.height(8.dp))
                RiskBadge(lvl, r.probability)
                r.reasons.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MessageListScreen(vm: MainViewModel, source: Source, act: MainActivity, open: (String) -> Unit) {
    val list by (if (source == Source.SMS) vm.sms else vm.email).collectAsState()
    vm.threshold.collectAsState().value
    val gmail by vm.gmailAccount.collectAsState()
    var filter by remember { mutableStateOf<RiskLevel?>(null) }

    if (source == Source.EMAIL && gmail == null) { ConnectGmailCard(vm); return }
    if (source == Source.SMS && !act.has(android.Manifest.permission.READ_SMS)) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text("Allow SMS permission in Settings to scan your messages.")
        }
        return
    }
    val shown = list.filter { filter == null || vm.settings.level(it.score, it.userLabel) == filter }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            FilterChip(filter == null, { filter = null }, { Text("All ${list.size}") })
            RiskLevel.entries.forEach { lvl ->
                val n = list.count { vm.settings.level(it.score, it.userLabel) == lvl }
                FilterChip(filter == lvl, { filter = if (filter == lvl) null else lvl }, { Text("${lvl.label()} $n") })
            }
            Spacer(Modifier.weight(1f))
            IconButton({ if (source == Source.SMS) vm.scanSmsInbox() else vm.syncGmail() }) { Icon(Icons.Default.Refresh, "Refresh") }
        }
        if (shown.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Nothing here yet. Tap refresh to scan.") }
        } else {
            LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shown, key = { it.key }) { MessageRow(vm, it) { open(it.key) } }
            }
        }
    }
}

@Composable
private fun ConnectGmailCard(vm: MainViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val error by vm.gmailError.collectAsState()
    val busy by vm.busy.collectAsState()
    var email by remember { mutableStateOf("") }
    var appPw by remember { mutableStateOf("") }
    var showPw by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        try {
            val r = Identity.getAuthorizationClient(ctx).getAuthorizationResultFromIntent(res.data)
            r.accessToken?.let { vm.onGmailToken(it) } ?: vm.gmailFailed("Gmail permission was not granted")
        } catch (e: Exception) {
            vm.gmailFailed(GmailAuth.describe(e))
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Email, null, Modifier.size(36.dp)); Spacer(Modifier.width(10.dp))
            Text("Connect Gmail", style = MaterialTheme.typography.headlineSmall)
        }
        Text("PhishGuard checks new inbox emails on the phone (nothing is uploaded anywhere) and alerts you only about phishing. " +
            "It can also move threats to Spam/Trash and send replies.", style = MaterialTheme.typography.bodyMedium)

        error?.let {
            Card(colors = CardDefaults.cardColors(containerColor = ThreatRed.copy(.12f))) {
                Text(it, Modifier.padding(12.dp), color = ThreatRed, style = MaterialTheme.typography.bodySmall)
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Option 1: Gmail App Password (easiest)", style = MaterialTheme.typography.titleMedium)
                Text("1. Turn on 2-Step Verification for your Google account (if it is off).\n" +
                    "2. Open the App Passwords page, type a name such as PhishGuard and press Create.\n" +
                    "3. Copy the 16-letter password Google shows and paste it below.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton({
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://myaccount.google.com/apppasswords")))
                }) { Text("Open App Passwords page") }
                OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Gmail address") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                OutlinedTextField(appPw, { appPw = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("16-letter App Password") },
                    visualTransformation = if (showPw) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton({ showPw = !showPw }) {
                            Icon(if (showPw) Icons.Default.VisibilityOff else Icons.Default.Visibility, "Show password")
                        }
                    })
                Text("This is not your normal Gmail password. It is stored encrypted on this phone and used only to talk to Gmail.",
                    style = MaterialTheme.typography.labelSmall)
                Button({ vm.connectWithAppPassword(email, appPw) },
                    enabled = busy == null && email.isNotBlank() && appPw.isNotBlank()) { Text("Connect") }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Option 2: Sign in with Google", style = MaterialTheme.typography.titleMedium)
                Text("Works only after a one-time Google Cloud setup (Gmail API + Android OAuth client for " +
                    "${GmailAuth.PACKAGE}, SHA-1 ${GmailAuth.SHA1}, and your address as a test user). See README.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton({
                    scope.launch {
                        try {
                            vm.gmailError.value = null
                            val r = GmailAuth.authorize(ctx)
                            if (r.hasResolution()) launcher.launch(IntentSenderRequest.Builder(r.pendingIntent!!.intentSender).build())
                            else vm.onGmailToken(r.accessToken!!)
                        } catch (e: Exception) {
                            vm.gmailFailed(GmailAuth.describe(e))
                        }
                    }
                }, enabled = busy == null) { Text("Sign in with Google") }
            }
        }
    }
}

@Composable
fun RiskBadge(level: RiskLevel, score: Double) {
    Text("${level.label()} · ${(score * 100).toInt()}%", color = Color.White, style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.background(level.color(), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 3.dp))
}

@Composable
private fun MessageRow(vm: MainViewModel, m: Message, onClick: () -> Unit) {
    val lvl = vm.settings.level(m.score, m.userLabel)
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(lvl.color(), RoundedCornerShape(50)))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row {
                    Icon(if (m.source == Source.SMS) Icons.Default.Sms else Icons.Default.Email, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(m.sender, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(DateFormat.getDateInstance(DateFormat.SHORT).format(Date(m.timestamp)), style = MaterialTheme.typography.labelSmall)
                }
                if (m.subject.isNotBlank()) Text(m.subject, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                Text(m.body.replace(Regex("\\s+"), " "), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
                RiskBadge(lvl, m.score)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailScreen(vm: MainViewModel, m: Message, close: () -> Unit) {
    val ctx = LocalContext.current
    vm.sms.collectAsState().value; vm.email.collectAsState().value // recompose on changes
    val cur = vm.get(m.key) ?: m
    val lvl = vm.settings.level(cur.score, cur.userLabel)
    var reply by remember { mutableStateOf("") }
    var trusted by remember { mutableStateOf(vm.isTrusted(cur)) }
    var confirm by remember { mutableStateOf<String?>(null) }

    Scaffold(topBar = {
        TopAppBar(title = { Text(if (cur.source == Source.SMS) "SMS" else "Email") },
            navigationIcon = { IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RiskBadge(lvl, cur.score)
            if (lvl == RiskLevel.THREAT) {
                Card(colors = CardDefaults.cardColors(containerColor = ThreatRed.copy(.12f))) {
                    Text("This looks like phishing. Don't open its links, call its numbers, or share passwords, PINs or OTP codes.",
                        Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text("From: ${cur.sender}", fontWeight = FontWeight.SemiBold)
            if (cur.subject.isNotBlank()) Text(cur.subject, style = MaterialTheme.typography.titleMedium)
            Text(DateFormat.getDateTimeInstance().format(Date(cur.timestamp)), style = MaterialTheme.typography.labelSmall)
            if (cur.reasons.isNotEmpty()) {
                Text("Why", style = MaterialTheme.typography.titleSmall)
                cur.reasons.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
            HorizontalDivider()
            Text(cur.body.take(8000), style = MaterialTheme.typography.bodyMedium)
            HorizontalDivider()

            Text("Actions", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ vm.markSafe(cur) }) { Text(if (cur.userLabel == 1) "Undo safe" else "Not a threat") }
                OutlinedButton({ vm.markThreat(cur) }) { Text(if (cur.userLabel == 2) "Undo threat" else "It's a threat") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(trusted, { trusted = it; vm.trust(cur, it) })
                Spacer(Modifier.width(8.dp)); Text("Trust this sender (never alert)")
            }
            if (cur.source == Source.EMAIL) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ confirm = "spam" }) { Text("Move to Spam") }
                    OutlinedButton({ confirm = "trash" }) { Text("Trash") }
                }
            } else {
                OutlinedButton({
                    ctx.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(cur.sender))))
                }) { Text("Open in Messages app (to delete / block)") }
            }
            OutlinedTextField(reply, { reply = it }, Modifier.fillMaxWidth(), label = { Text("Reply") }, minLines = 2)
            Button({ confirm = "reply" }, enabled = reply.isNotBlank()) { Text("Send reply") }
            if (lvl == RiskLevel.THREAT) Text("Replying to a phishing sender confirms your number/address is active.",
                style = MaterialTheme.typography.bodySmall, color = ThreatRed)
        }
    }

    confirm?.let { action ->
        val text = when (action) {
            "spam" -> "Move this email to Spam in Gmail?"
            "trash" -> "Move this email to Trash in Gmail? (Gmail keeps it in Trash for 30 days)"
            else -> "Send this reply to ${cur.sender}?"
        }
        AlertDialog(onDismissRequest = { confirm = null }, text = { Text(text) },
            confirmButton = {
                TextButton({
                    confirm = null
                    when {
                        action == "reply" && cur.source == Source.SMS -> vm.replySms(cur, reply)
                        action == "reply" -> vm.gmailAction(cur, "reply", reply)
                        else -> { vm.gmailAction(cur, action); close() }
                    }
                    if (action == "reply") reply = ""
                }) { Text("Yes") }
            },
            dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } })
    }
}

@Composable
private fun SettingsScreen(vm: MainViewModel, act: MainActivity, askPerms: () -> Unit) {
    val thr by vm.threshold.collectAsState()
    val gmail by vm.gmailAccount.collectAsState()
    var scanSms by remember { mutableStateOf(vm.settings.scanSms) }
    var scanEmail by remember { mutableStateOf(vm.settings.scanEmail) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Alert sensitivity", style = MaterialTheme.typography.titleMedium)
        val opts = listOf("Strict" to 0.4, "Balanced" to 0.6, "Relaxed" to 0.8)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            opts.forEach { (name, v) -> FilterChip(kotlin.math.abs(thr - v) < 0.01, { vm.setThreshold(v) }, { Text(name) }) }
        }
        Text("Strict alerts more (may include promotions). Relaxed alerts only on very likely phishing. Current: ${(thr * 100).toInt()}%",
            style = MaterialTheme.typography.bodySmall)

        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(scanSms, { scanSms = it; vm.settings.scanSms = it }); Spacer(Modifier.width(8.dp)); Text("Scan incoming SMS")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(scanEmail, { scanEmail = it; vm.settings.scanEmail = it }); Spacer(Modifier.width(8.dp)); Text("Scan Gmail every 15 minutes")
        }

        HorizontalDivider()
        Text("Gmail", style = MaterialTheme.typography.titleMedium)
        if (gmail != null) {
            Text("Connected: $gmail (" + (if (vm.settings.gmailMode == "imap") "App Password" else "Google sign-in") + ")")
            vm.settings.lastGmailError?.let { Text("Last error: $it", color = ThreatRed, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ vm.syncGmail() }) { Text("Check now") }
                OutlinedButton({ vm.disconnectGmail() }) { Text("Disconnect") }
            }
        } else Text("Not connected. Open the Email tab to sign in.")

        HorizontalDivider()
        Text("Permissions", style = MaterialTheme.typography.titleMedium)
        act.neededPermissions().forEach { p ->
            StatusLine(act.has(p), p.substringAfterLast('.'))
        }
        Button(askPerms) { Text("Grant permissions") }
        OutlinedButton({
            act.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + act.packageName)))
        }) { Text("Open app settings") }
        Text("If SMS permissions are greyed out (Android 13+ sideloaded apps): App settings → ⋮ → Allow restricted settings.",
            style = MaterialTheme.typography.bodySmall)
        OutlinedButton({ vm.rescanSms() }) { Text("Re-scan SMS inbox") }

        HorizontalDivider()
        Text("About the model", style = MaterialTheme.typography.titleMedium)
        Text("Runs fully on the phone. Email: word+character TF-IDF with a linear SVM + Naive Bayes ensemble trained on CEAS-08. " +
            "SMS: same design trained on the UCI SMS Spam Collection plus a Bangladeshi SMS set (Bengali, Banglish, code-mixed).Plus red-flag rules (IP links, shortened links asking for credentials).",
            style = MaterialTheme.typography.bodySmall)
    }
}
