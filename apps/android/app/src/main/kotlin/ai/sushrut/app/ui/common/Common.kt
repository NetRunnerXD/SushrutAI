package ai.sushrut.app.ui.common

import ai.sushrut.app.R
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.Radius
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutChip
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType

/** Standard screen: safe-area padding, optional back row and heading, scrolling column. */
@Composable
fun ScreenScaffold(
    title: String?,
    onBack: (() -> Unit)?,
    actions: @Composable () -> Unit = {},
    scroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(Sushrut.colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(horizontal = Spacing.xl, vertical = Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        if (onBack != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BackButton(onBack)
                Spacer(Modifier.weight(1f))
                actions()
            }
        }
        if (title != null) {
            Text(title, style = Sushrut.type.headlineMedium, color = Sushrut.colors.text, modifier = Modifier.semantics { heading() })
        }
        content()
    }
}

@Composable
fun BackButton(onBack: () -> Unit) {
    Row(
        Modifier.clickable(role = Role.Button, onClick = onBack).padding(vertical = Spacing.sm, horizontal = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = Sushrut.colors.text)
        Spacer(Modifier.width(Spacing.sm))
        Text(stringResource(R.string.back), style = Sushrut.type.labelLarge, color = Sushrut.colors.text)
    }
}

/** A row with a title, optional explanation and a switch; the whole row is the touch target. */
@Composable
fun SwitchRow(title: String, body: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = Sushrut.colors
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Switch) { onChange(!checked) }.padding(vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Sushrut.type.titleMedium, color = c.text)
            if (body != null) Text(body, style = Sushrut.type.bodyMedium, color = c.textMuted)
        }
        Spacer(Modifier.width(Spacing.md))
        Switch(checked, onCheckedChange = null, colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceChips(options: List<Pair<T, String>>, selected: T?, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        options.forEach { (v, label) -> SushrutChip(label, v == selected, { onSelect(v) }) }
    }
}

@Composable
fun Field(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
          keyboard: KeyboardType = KeyboardType.Text, placeholder: String? = null, singleLine: Boolean = true) {
    val c = Sushrut.colors
    OutlinedTextField(
        value = value, onValueChange = onChange, modifier = modifier.fillMaxWidth(),
        label = { Text(label) }, singleLine = singleLine,
        placeholder = placeholder?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        shape = RoundedCornerShape(Radius.lg), textStyle = Sushrut.type.bodyLarge,
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.accent, unfocusedBorderColor = c.outline,
            focusedLabelColor = c.accent, cursorColor = c.accent, focusedTextColor = c.text, unfocusedTextColor = c.text,
            unfocusedLabelColor = c.textMuted),
    )
}

/** Confirmation for destructive or irreversible actions. */
@Composable
fun ConfirmDialog(title: String, body: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val c = Sushrut.colors
    // Resolved here, not inside the dialog: a dialog window re-provides the system context, which would drop
    // the in-app language override (see MainActivity.Localized).
    val cancel = stringResource(R.string.cancel)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text(title, style = Sushrut.type.titleLarge, color = c.text) },
        text = { Text(body, style = Sushrut.type.bodyMedium, color = c.textMuted) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = c.danger, style = Sushrut.type.labelLarge) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(cancel, color = c.text, style = Sushrut.type.labelLarge) } },
    )
}

@Composable
fun DangerButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) =
    SushrutButton(text, onClick, modifier.fillMaxWidth(), tone = ButtonTone.SECONDARY)
