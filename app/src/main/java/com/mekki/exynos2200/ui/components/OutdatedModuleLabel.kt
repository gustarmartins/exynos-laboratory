package com.mekki.exynos2200.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mekki.exynos2200.BuildConfig
import com.mekki.exynos2200.R
import com.mekki.exynos2200.ui.theme.LocalExynosColors

/** Replaces the header's status line while the running module is older than the bundled one. */
@Composable
internal fun OutdatedModuleLabel(version: String?, onUpdate: () -> Unit) {
    val colors = LocalExynosColors.current
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.cd_update_module, BuildConfig.MODULE_VERSION),
                onClick = onUpdate,
            )
            .testTag("module-update"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            stringResource(R.string.status_module_only, version.orEmpty()).trim(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Surface(shape = CircleShape, color = colors.warningContainer, contentColor = colors.warning) {
            Text(
                stringResource(R.string.action_update),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}
