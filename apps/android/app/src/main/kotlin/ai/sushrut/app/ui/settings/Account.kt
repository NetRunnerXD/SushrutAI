package ai.sushrut.app.ui.settings

import ai.sushrut.ai.AiRouter
import ai.sushrut.ai.ServerAccount
import ai.sushrut.app.R
import ai.sushrut.app.ui.common.ConfirmDialog
import ai.sushrut.app.ui.common.Field
import ai.sushrut.data.SettingsRepository
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.Radius
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Where this phone stands with the SushrutAI server account. */
sealed interface AccountState {
    data object Loading : AccountState
    /** No server address yet: sign-in needs one. */
    data object NoServer : AccountState
    data object Guest : AccountState
    data class SignedIn(val email: String) : AccountState
}

/** Which form the sign-in window shows. */
enum class SignInMode { SIGN_IN, SIGN_UP, RESET }

/** Steps of the sign-in window. Creating an account and resetting a password both go through an emailed code. */
sealed interface SignInStep {
    data class Form(val mode: SignInMode) : SignInStep
    data class Code(val mode: SignInMode, val email: String) : SignInStep
    /** [code] is null when the question came from a password sign-in. */
    data class AskMerge(val mode: SignInMode, val email: String, val code: String?, val records: Int) : SignInStep
    data class Done(val email: String, val outcome: String, val passwordChanged: Boolean) : SignInStep
}

/** What went wrong, for the window to show in the person's language. [Server] carries the server's own reason. */
sealed interface SignInError {
    data object BadEmail : SignInError
    data object ShortPassword : SignInError
    data object WrongCode : SignInError
    data object WrongPassword : SignInError
    data object Locked : SignInError
    data object NoEmail : SignInError
    data class Server(val why: String) : SignInError
}

const val MIN_PASSWORD = 8
private val EMAIL = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

@HiltViewModel
class AccountViewModel @Inject constructor(
    private val ai: AiRouter,
    private val settings: SettingsRepository,
) : ViewModel() {
    val state = MutableStateFlow<AccountState>(AccountState.Loading)
    val step = MutableStateFlow<SignInStep>(SignInStep.Form(SignInMode.SIGN_IN))
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<SignInError?>(null)
    /** Kept here, not in the screen, so a merge question can send it again; cleared once signed in. */
    private var password = ""

    fun refresh() = viewModelScope.launch {
        val (acct, _) = ai.account()
        state.value = when {
            acct == null -> AccountState.NoServer
            else -> runCatching { acct.info() }.getOrNull()?.let { i -> if (i.signedIn) AccountState.SignedIn(i.email ?: "") else null }
                ?: AccountState.Guest
        }
    }

    fun show(mode: SignInMode) { step.value = SignInStep.Form(mode); error.value = null; password = "" }

    fun signIn(email: String, pw: String) {
        if (!EMAIL.matches(email.trim())) { error.value = SignInError.BadEmail; return }
        password = pw
        finish(SignInMode.SIGN_IN, email.trim(), null, null)
    }

    /** Sign up or reset: check the form, then email the code. */
    fun sendCode(mode: SignInMode, email: String, pw: String) = viewModelScope.launch {
        if (!EMAIL.matches(email.trim())) { error.value = SignInError.BadEmail; return@launch }
        if (pw.length < MIN_PASSWORD) { error.value = SignInError.ShortPassword; return@launch }
        password = pw
        resend(mode, email.trim())
    }

    fun resend(mode: SignInMode, email: String) = viewModelScope.launch {
        val acct = ai.account().first ?: return@launch
        busy.value = true; error.value = null
        val r = acct.requestCode(email, settings.settings.first().language)
        busy.value = false
        when (r) {
            ServerAccount.CodeSent.Sent -> step.value = SignInStep.Code(mode, email)
            ServerAccount.CodeSent.NoEmail -> error.value = SignInError.NoEmail
            is ServerAccount.CodeSent.Failed -> error.value = SignInError.Server(r.why)
        }
    }

    /** Sends the sign-in ([code] null) or the code with the new password; [choice] answers the merge question. */
    fun finish(mode: SignInMode, email: String, code: String?, choice: String?) = viewModelScope.launch {
        val acct = ai.account().first ?: return@launch
        busy.value = true; error.value = null
        val r = if (code == null) acct.login(email, password, choice) else acct.verify(email, code, password, choice)
        busy.value = false
        when (r) {
            is ServerAccount.Verify.Ok -> {
                password = ""
                ai.forgetSession()
                step.value = SignInStep.Done(email, r.outcome, r.passwordChanged)
                refresh()
            }
            is ServerAccount.Verify.AskMerge -> step.value = SignInStep.AskMerge(mode, email, code, r.records)
            ServerAccount.Verify.WrongCode -> { error.value = SignInError.WrongCode; step.value = SignInStep.Code(mode, email) }
            ServerAccount.Verify.WrongPassword -> { error.value = SignInError.WrongPassword; step.value = SignInStep.Form(mode) }
            ServerAccount.Verify.Locked -> { error.value = SignInError.Locked; step.value = SignInStep.Form(mode) }
            is ServerAccount.Verify.Failed -> error.value = SignInError.Server(r.why)
        }
    }

    fun signOut() = viewModelScope.launch {
        ai.account().first?.signOut()
        ai.forgetSession()
        refresh()
    }
}

/** Settings → Account: invite to sign in, or show the email with Sign out. Opens the sign-in window. */
@Composable
fun AccountSection(vm: AccountViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    var confirmOut by remember { mutableStateOf(false) }
    val c = Sushrut.colors
    LaunchedEffect(Unit) { vm.refresh() }

    SectionLabel(stringResource(R.string.account_section))
    when (val s = state) {
        AccountState.Loading -> {}
        AccountState.NoServer -> Text(stringResource(R.string.account_needs_server), style = Sushrut.type.bodyMedium, color = c.textMuted)
        AccountState.Guest -> SushrutCard(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.account_guest), style = Sushrut.type.bodyLarge, color = c.text)
            SushrutButton(stringResource(R.string.account_title), { vm.show(SignInMode.SIGN_IN); open = true }, Modifier.fillMaxWidth().padding(top = Spacing.sm))
        }
        is AccountState.SignedIn -> SushrutCard(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.account_signed_in_as, s.email), style = Sushrut.type.titleMedium, color = c.text)
            Text(stringResource(R.string.account_records_on_phone), style = Sushrut.type.bodyMedium, color = c.textMuted)
            SushrutButton(stringResource(R.string.account_sign_out), { confirmOut = true }, Modifier.fillMaxWidth().padding(top = Spacing.sm),
                tone = ButtonTone.SECONDARY)
        }
    }
    if (open) SignInDialog(vm) { open = false }
    if (confirmOut) ConfirmDialog(stringResource(R.string.account_sign_out), stringResource(R.string.account_sign_out_confirm),
        stringResource(R.string.account_sign_out), { confirmOut = false; vm.signOut() }, { confirmOut = false })
}

/** A password box with a show/hide button. */
@Composable
private fun PasswordField(value: String, onChange: (String) -> Unit, label: String, show: String, hide: String, hint: String? = null) {
    val c = Sushrut.colors
    var shown by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value, onValueChange = { onChange(it.take(128)) }, modifier = Modifier.fillMaxWidth(),
        label = { Text(label) }, singleLine = true,
        supportingText = hint?.let { { Text(it) } },
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = {
            IconButton({ shown = !shown }) {
                Icon(if (shown) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = if (shown) hide else show)
            }
        },
        shape = RoundedCornerShape(Radius.lg), textStyle = Sushrut.type.bodyLarge,
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.accent, unfocusedBorderColor = c.outline,
            focusedLabelColor = c.accent, cursorColor = c.accent, focusedTextColor = c.text, unfocusedTextColor = c.text,
            unfocusedLabelColor = c.textMuted),
    )
}

/** The sign-in window: Sign in (email and password) or Create account, and Forgot password. Creating an account
 *  and resetting a password email a 6-digit code; then this phone's records question if needed; then done. */
@Composable
fun SignInDialog(vm: AccountViewModel, onClose: () -> Unit) {
    val step by vm.step.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    val c = Sushrut.colors
    // Resolved here, not inside the dialog window, which would drop the in-app language (see ConfirmDialog)
    val title = stringResource(R.string.account_title)
    val resetTitle = stringResource(R.string.account_reset_title)
    val tabSignIn = stringResource(R.string.account_sign_in)
    val tabSignUp = stringResource(R.string.account_sign_up)
    val introSignIn = stringResource(R.string.account_intro)
    val introSignUp = stringResource(R.string.account_sign_up_intro)
    val introReset = stringResource(R.string.account_reset_intro)
    val emailLabel = stringResource(R.string.account_email)
    val pwLabel = stringResource(R.string.account_password)
    val newPwLabel = stringResource(R.string.account_new_password)
    val pwRule = stringResource(R.string.account_password_rule, MIN_PASSWORD)
    val show = stringResource(R.string.account_show_password)
    val hide = stringResource(R.string.account_hide_password)
    val forgot = stringResource(R.string.account_forgot)
    val back = stringResource(R.string.account_back_to_sign_in)
    val sendCode = stringResource(R.string.account_send_code)
    val codeLabel = stringResource(R.string.account_code)
    val savePw = stringResource(R.string.account_save_password)
    val resend = stringResource(R.string.account_resend)
    val otherEmail = stringResource(R.string.account_other_email)
    val mergeTitle = stringResource(R.string.account_merge_title)
    val merge = stringResource(R.string.account_merge)
    val leave = stringResource(R.string.account_leave)
    val cont = stringResource(R.string.account_continue)
    val cancel = stringResource(R.string.cancel)
    val errors = mapOf(
        SignInError.BadEmail to stringResource(R.string.account_bad_email),
        SignInError.ShortPassword to stringResource(R.string.account_password_short, MIN_PASSWORD),
        SignInError.WrongCode to stringResource(R.string.account_wrong_code),
        SignInError.WrongPassword to stringResource(R.string.account_wrong_password),
        SignInError.Locked to stringResource(R.string.account_locked),
        SignInError.NoEmail to stringResource(R.string.account_no_email),
    )
    val codeSent = (step as? SignInStep.Code)?.let { stringResource(R.string.account_code_sent, it.email) }
    val mergeBody = (step as? SignInStep.AskMerge)?.let { stringResource(R.string.account_merge_body, it.records) }
    val done = (step as? SignInStep.Done)?.let {
        when {
            it.outcome == "merged" -> stringResource(R.string.account_done_merged)
            it.passwordChanged -> stringResource(R.string.account_done_password)
            it.outcome == "signed_in" -> stringResource(R.string.account_done_signed_in, it.email)
            else -> stringResource(R.string.account_done_created, it.email)
        }
    }
    val mode = when (val s = step) {
        is SignInStep.Form -> s.mode
        is SignInStep.Code -> s.mode
        is SignInStep.AskMerge -> s.mode
        is SignInStep.Done -> SignInMode.SIGN_IN
    }
    val go = { m: SignInMode -> password = ""; code = ""; vm.show(m) }

    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth().background(c.surfaceRaised, RoundedCornerShape(Radius.xl)).padding(Spacing.xl)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Text(if (mode == SignInMode.RESET) resetTitle else title, style = Sushrut.type.titleLarge, color = c.text)
            val s = step
            if (s is SignInStep.Form && mode != SignInMode.RESET) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    for ((m, label) in listOf(SignInMode.SIGN_IN to tabSignIn, SignInMode.SIGN_UP to tabSignUp)) {
                        SushrutButton(label, { if (mode != m) go(m) }, Modifier.weight(1f),
                            tone = if (mode == m) ButtonTone.PRIMARY else ButtonTone.SECONDARY)
                    }
                }
            }
            error?.let { e -> Text(errors[e] ?: (e as? SignInError.Server)?.why ?: "", style = Sushrut.type.bodyMedium, color = c.danger) }
            when (s) {
                is SignInStep.Form -> {
                    Text(when (mode) { SignInMode.SIGN_IN -> introSignIn; SignInMode.SIGN_UP -> introSignUp; SignInMode.RESET -> introReset },
                        style = Sushrut.type.bodyMedium, color = c.textMuted)
                    Field(email, { email = it }, emailLabel, keyboard = KeyboardType.Email, placeholder = "name@example.com")
                    if (mode == SignInMode.SIGN_IN) {
                        PasswordField(password, { password = it }, pwLabel, show, hide)
                        SushrutButton(tabSignIn, { vm.signIn(email, password) }, Modifier.fillMaxWidth(),
                            enabled = !busy && email.isNotBlank() && password.isNotEmpty())
                        SushrutButton(forgot, { go(SignInMode.RESET) }, Modifier.fillMaxWidth(), tone = ButtonTone.QUIET)
                    } else {
                        PasswordField(password, { password = it }, if (mode == SignInMode.SIGN_UP) pwLabel else newPwLabel, show, hide, pwRule)
                        SushrutButton(sendCode, { vm.sendCode(mode, email, password) }, Modifier.fillMaxWidth(),
                            enabled = !busy && email.isNotBlank() && password.isNotEmpty())
                        if (mode == SignInMode.RESET) SushrutButton(back, { go(SignInMode.SIGN_IN) }, Modifier.fillMaxWidth(), tone = ButtonTone.QUIET)
                    }
                    SushrutButton(cancel, onClose, Modifier.fillMaxWidth(), tone = ButtonTone.QUIET)
                }
                is SignInStep.Code -> {
                    Text(codeSent ?: "", style = Sushrut.type.bodyMedium, color = c.text)
                    Field(code, { code = it.filter(Char::isDigit).take(6) }, codeLabel, keyboard = KeyboardType.NumberPassword)
                    SushrutButton(if (mode == SignInMode.RESET) savePw else tabSignUp, { vm.finish(mode, s.email, code, null) },
                        Modifier.fillMaxWidth(), enabled = !busy && code.length == 6)
                    SushrutButton(resend, { code = ""; vm.resend(mode, s.email) }, Modifier.fillMaxWidth(), tone = ButtonTone.QUIET, enabled = !busy)
                    SushrutButton(otherEmail, { go(mode) }, Modifier.fillMaxWidth(), tone = ButtonTone.QUIET)
                }
                is SignInStep.AskMerge -> {
                    Text(mergeTitle, style = Sushrut.type.titleMedium, color = c.text)
                    Text(mergeBody ?: "", style = Sushrut.type.bodyMedium, color = c.text)
                    SushrutButton(merge, { vm.finish(s.mode, s.email, s.code, "merge") }, Modifier.fillMaxWidth(), enabled = !busy)
                    SushrutButton(leave, { vm.finish(s.mode, s.email, s.code, "leave") }, Modifier.fillMaxWidth(), tone = ButtonTone.SECONDARY, enabled = !busy)
                }
                is SignInStep.Done -> {
                    SushrutCard(Modifier.fillMaxWidth(), tint = c.okSoft) { Text(done ?: "", style = Sushrut.type.bodyLarge, color = c.text) }
                    SushrutButton(cont, onClose, Modifier.fillMaxWidth())
                }
            }
        }
    }
}
