package org.strophe.app

import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog

class MainActivity : ComponentActivity() {
    private lateinit var profiles: ProfileList
    private lateinit var factory: ProfileWebViewFactory
    private val boundByProfile = HashMap<String, BoundWebView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ProfileDeletion.processPending(applicationContext)
        profiles = SharedPrefsProfileList(applicationContext)
        factory = ProfileWebViewFactory(
            this,
            permissionHandler = AlertDialogProfilePermissionHandler(this)
        )
        val supported = ProfileWebViewFactory.isMultiProfileSupported()
        setContent {
            if (supported) {
                StropheApp()
            } else {
                UnsupportedApp()
            }
        }
    }

    override fun onDestroy() {
        for (bound in boundByProfile.values.toList()) {
            bound.destroy()
        }
        boundByProfile.clear()
        super.onDestroy()
    }

    @Composable
    private fun UnsupportedApp() {
        MaterialTheme {
            Surface(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Profile isolation is not supported",
                        style = MaterialTheme.typography.headlineSmall
                    )
                    Text(
                        text = "This WebView provider does not support MULTI_PROFILE. No web view was created.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun StropheApp() {
        var entries by remember { mutableStateOf(profiles.all()) }
        var activeEntry by remember { mutableStateOf<ProfileEntry?>(entries.firstOrNull()) }
        var activeBound by remember { mutableStateOf<BoundWebView?>(null) }
        var address by remember { mutableStateOf(activeEntry?.lastUrl ?: "") }
        var showSheet by remember { mutableStateOf(false) }
        var popupBound by remember { mutableStateOf<BoundWebView?>(null) }
        var bindError by remember { mutableStateOf<String?>(null) }
        var newLabel by remember { mutableStateOf("") }
        var renameTarget by remember { mutableStateOf<ProfileEntry?>(null) }
        var renameLabel by remember { mutableStateOf("") }
        val sheetState = rememberModalBottomSheetState()

        fun activate(entry: ProfileEntry?) {
            bindError = null
            activeEntry = entry
            if (entry == null) {
                activeBound = null
                address = ""
                return
            }
            val key = profiles.profileName(entry.id)
            val bound: BoundWebView
            val existing = boundByProfile[key]
            if (existing != null) {
                bound = existing
            } else {
                when (val result = factory.create(key)) {
                    is ProfileWebViewFactory.Result.Success -> {
                        val created = result.bound
                        created.onPopupCreated = { child -> popupBound = child }
                        boundByProfile[key] = created
                        bound = created
                    }
                    is ProfileWebViewFactory.Result.Failure -> {
                        bindError = result.error
                        activeBound = null
                        address = entry.lastUrl
                        return
                    }
                }
            }
            activeBound = bound
            address = entry.lastUrl
            val url = entry.lastUrl.trim()
            if (url.isNotEmpty()) {
                bound.webView?.loadUrl(url)
            }
        }

        fun deleteEntry(entry: ProfileEntry) {
            val removed = profiles.delete(entry.id)
            if (removed == null) return
            val key = profiles.profileName(entry.id)
            ProfileDeletion.queue(applicationContext, key)
            factory.permissionStore.clearProfile(key)
            boundByProfile.remove(key)?.destroy()
            entries = profiles.all()
            if (activeEntry?.id == entry.id) {
                activeEntry = null
                activeBound = null
                address = ""
                entries.firstOrNull()?.let { activate(it) }
            }
        }

        LaunchedEffect(Unit) {
            if (activeEntry == null) {
                entries.firstOrNull()?.let { activate(it) }
            }
        }

        MaterialTheme {
            Surface(modifier = Modifier.fillMaxSize()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val current = activeEntry
                        if (current != null) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .background(Color(current.colorArgb), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = current.monogram,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = current.label,
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = "One visible view",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        } else {
                            Text(
                                text = "No profiles yet",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Button(onClick = { showSheet = true }) {
                            Text("Profiles")
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = { activeBound?.webView?.goBack() },
                            enabled = activeBound != null
                        ) {
                            Text("Back")
                        }
                        TextButton(
                            onClick = { activeBound?.webView?.reload() },
                            enabled = activeBound != null
                        ) {
                            Text("Reload")
                        }
                        OutlinedTextField(
                            value = address,
                            onValueChange = { address = it },
                            singleLine = true,
                            placeholder = { Text("https://...") },
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                val entry = activeEntry ?: return@TextButton
                                val url = normalizeUrl(address) ?: return@TextButton
                                address = url
                                profiles.updateUrl(entry.id, url)
                                entries = profiles.all()
                                activeEntry = entries.firstOrNull { it.id == entry.id } ?: entry
                                activeBound?.webView?.loadUrl(url)
                            },
                            enabled = activeBound != null
                        ) {
                            Text("Go")
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .background(Color.White)
                    ) {
                        if (activeBound != null) {
                            AndroidView(
                                factory = { ctx ->
                                    FrameLayout(ctx).apply {
                                        layoutParams = ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                    }
                                },
                                update = { container ->
                                    container.removeAllViews()
                                    val view = activeBound?.webView
                                    if (view != null) {
                                        (view.parent as? ViewGroup)?.removeView(view)
                                        container.addView(
                                            view,
                                            FrameLayout.LayoutParams(
                                                ViewGroup.LayoutParams.MATCH_PARENT,
                                                ViewGroup.LayoutParams.MATCH_PARENT
                                            )
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = bindError
                                        ?: if (entries.isEmpty()) "Create a profile to start" else "Select a profile",
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                if (entries.isEmpty()) {
                                    Button(
                                        onClick = { showSheet = true },
                                        modifier = Modifier.padding(top = 12.dp)
                                    ) {
                                        Text("Create profile")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (showSheet) {
                ModalBottomSheet(
                    onDismissRequest = { showSheet = false },
                    sheetState = sheetState
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                    ) {
                        Text(
                            text = "Profiles",
                            style = MaterialTheme.typography.titleLarge
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = newLabel,
                                onValueChange = { newLabel = it },
                                label = { Text("New profile") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    val created = profiles.create(newLabel)
                                    newLabel = ""
                                    entries = profiles.all()
                                    showSheet = false
                                    activate(created)
                                }
                            ) {
                                Text("Create")
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        for (entry in entries) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(Color(entry.colorArgb), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = entry.monogram,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(entry.label, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        text = if (activeEntry?.id == entry.id) "Active" else "Tap Switch",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                                if (activeEntry?.id != entry.id) {
                                    TextButton(
                                        onClick = {
                                            showSheet = false
                                            activate(entry)
                                        }
                                    ) {
                                        Text("Switch")
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        renameTarget = entry
                                        renameLabel = entry.label
                                    }
                                ) {
                                    Text("Rename")
                                }
                                TextButton(onClick = { deleteEntry(entry) }) {
                                    Text("Delete")
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }

            renameTarget?.let { target ->
                AlertDialog(
                    onDismissRequest = { renameTarget = null },
                    title = { Text("Rename profile") },
                    text = {
                        OutlinedTextField(
                            value = renameLabel,
                            onValueChange = { renameLabel = it },
                            singleLine = true
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                val updated = profiles.rename(target.id, renameLabel)
                                if (updated != null) {
                                    entries = profiles.all()
                                    if (activeEntry?.id == target.id) {
                                        activeEntry = updated
                                    }
                                    renameTarget = null
                                }
                            }
                        ) {
                            Text("Save")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { renameTarget = null }) {
                            Text("Cancel")
                        }
                    }
                )
            }

            popupBound?.let { popup ->
                Dialog(
                    onDismissRequest = {
                        popup.destroy()
                        popupBound = null
                    }
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(520.dp)
                    ) {
                        AndroidView(
                            factory = { ctx ->
                                FrameLayout(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                }
                            },
                            update = { container ->
                                container.removeAllViews()
                                val view = popup.webView
                                if (view != null) {
                                    (view.parent as? ViewGroup)?.removeView(view)
                                    container.addView(
                                        view,
                                        FrameLayout.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }

    private fun normalizeUrl(value: String): String? {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }
}
