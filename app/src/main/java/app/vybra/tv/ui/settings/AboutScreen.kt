/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.vybra.tv.ui.settings

import app.vybra.tv.ui.ScreenHeader
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.vybra.tv.BuildConfig
import app.vybra.tv.R
import app.vybra.tv.core.ProjectInfo

/**
 * VYBRA: Acerca de — versión, qué es y crédito legal GPL del proyecto base.
 * Sin chequeo de actualizaciones ni donaciones del upstream: las
 * actualizaciones de Vybra TV llegan por el canal de Mathias.
 */
@Composable
fun AboutScreen(onBack: () -> Unit) {

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        ScreenHeader(stringResource(R.string.about_title)) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }

        Spacer(Modifier.height(20.dp))

        Section(stringResource(R.string.about_version)) {
            Text("VYBRA TV ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
        }

        Spacer(Modifier.height(16.dp))

        Section(stringResource(R.string.about_what_is_title)) {
            Text(
                stringResource(R.string.about_tmdb_credit),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.about_what_is_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(16.dp))

        Section(stringResource(R.string.about_built_open_title)) {
            Text(
                stringResource(R.string.about_built_open_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(16.dp))

        Section(stringResource(R.string.about_licence_links_title)) {
            LinkLine(
                stringResource(R.string.about_licence_label),
                ProjectInfo.LICENSE_NAME,
                url = ProjectInfo.LICENSE_URL,
            )
            LinkLine(stringResource(R.string.about_source_code), ProjectInfo.SOURCE_URL.removePrefix("https://"))
            LinkLine(stringResource(R.string.about_report_bug), ProjectInfo.ISSUES_URL.removePrefix("https://"))
            // The Play build is installed and updated from Play; it doesn't send people to APKs.
            if (!BuildConfig.PLAY_STORE) {
                LinkLine(stringResource(R.string.about_install_page), ProjectInfo.RELEASES_URL.removePrefix("https://"))
            }
            // Only a fork has an upstream to credit.
            if (ProjectInfo.UPSTREAM_REPO_SLUG != ProjectInfo.REPO_SLUG) {
                LinkLine(stringResource(R.string.about_upstream_project), ProjectInfo.UPSTREAM_URL.removePrefix("https://"))
            }
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.about_free_software_notice),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    Spacer(Modifier.height(8.dp))
    Column(Modifier.widthIn(max = 760.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
}

/**
 * A tappable link row. Focusable on purpose: on a TV this is what lets the d-pad travel down the
 * About screen (and so scroll it) — a screen of plain Text has nothing to carry the scroll. Clicking
 * opens the URL in a browser, or shows it as a toast where there is no browser (some TV boxes).
 */
@Composable
private fun LinkLine(label: String, value: String, url: String = "https://$value") {
    val context = LocalContext.current
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(8.dp))
            .then(
                if (focused) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f))
                else Modifier,
            )
            .clickable {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }.onFailure { Toast.makeText(context, url, Toast.LENGTH_LONG).show() }
            }
            .padding(vertical = 6.dp, horizontal = 6.dp),
    ) {
        Text(
            "$label:  ",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    }
}
