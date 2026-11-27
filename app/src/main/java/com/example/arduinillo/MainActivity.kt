package com.example.arduinillo

import android.content.res.ColorStateList
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.example.arduinillo.databinding.ActivityLoginBinding
import com.example.arduinillo.databinding.ActivityMainBinding
import com.example.arduinillo.databinding.DialogCredentialBinding
import com.example.arduinillo.databinding.DialogCredentialStateBinding
import com.example.arduinillo.databinding.DialogFormTitleBinding
import com.example.arduinillo.databinding.DialogUserBinding
import com.example.arduinillo.databinding.RowCredentialBinding
import com.example.arduinillo.databinding.RowEventBinding
import com.example.arduinillo.databinding.RowUserBinding
import com.example.arduinillo.databinding.ScreenBarrierBinding
import com.example.arduinillo.databinding.ScreenCredentialsBinding
import com.example.arduinillo.databinding.ScreenHistoryBinding
import com.example.arduinillo.databinding.ScreenUsersBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private enum class Screen { BARRIER, HISTORY, USERS, CREDENTIALS }

    private data class EventViews(val list: LinearLayout, val empty: View)

    private enum class CredentialType(@get:StringRes val label: Int) {
        LLAVERO(R.string.kind_fob), TARJETA(R.string.kind_card)
    }

    private enum class CredentialState(@get:StringRes val label: Int) {
        ACTIVO(R.string.state_active), INACTIVO(R.string.state_inactive),
        PERDIDO(R.string.state_lost), BLOQUEADO(R.string.state_blocked)
    }

    private val network = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val dateFormat = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault())
    private lateinit var panel: ActivityMainBinding
    private var eventViews: EventViews? = null
    private var activeDialog: AlertDialog? = null
    private val confirmation = BootstrapConfirmation(this)
    private var api: AccessApi? = null
    private var dashboard: JSONObject? = null
    private var screen = Screen.BARRIER
    private var running = false
    private var polling = false
    private var generation = 0
    private var viewVersion = 0
    private var lastRender: String? = null
    private var inProgress = false
    private val poll = object : Runnable {
        override fun run() {
            if (!running) return
            refresh()
            handler.postDelayed(this, 1800)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        showLogin()
    }

    override fun onStart() {
        super.onStart()
        running = true
        handler.post(poll)
    }

    override fun onStop() {
        running = false
        handler.removeCallbacks(poll)
        super.onStop()
    }

    override fun onDestroy() {
        generation++
        confirmation.dismiss()
        activeDialog?.dismiss()
        handler.removeCallbacksAndMessages(null)
        network.shutdownNow()
        super.onDestroy()
    }

    private fun showRoot(root: View) {
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun showLogin() {
        val binding = ActivityLoginBinding.inflate(layoutInflater)
        showRoot(binding.root)
        binding.apiAddress.setText(getPreferences(MODE_PRIVATE).getString("address", ""))
        binding.signIn.setOnClickListener { login(binding) }
        binding.loginPassword.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            login(binding)
            true
        }
    }

    private fun login(binding: ActivityLoginBinding) {
        if (inProgress) return
        val address = binding.apiAddress.value()
        val username = binding.loginUsername.value()
        val password = binding.loginPassword.text.toString()

        binding.loginStatus.isVisible = false
        binding.apiAddressField.error = fieldError(address.isEmpty(), R.string.required_api)
        binding.loginUsernameField.error = fieldError(username.isEmpty(), R.string.required_username)
        binding.loginPasswordField.error = fieldError(password.isEmpty(), R.string.required_password)
        val invalidField = listOf(binding.apiAddressField, binding.loginUsernameField, binding.loginPasswordField)
            .firstOrNull { it.error != null }
        if (invalidField != null) {
            invalidField.editText?.requestFocus()
            return
        }

        val server = try {
            AccessApi(address)
        } catch (_: IllegalArgumentException) {
            binding.apiAddressField.error = getString(R.string.invalid_api)
            binding.apiAddress.requestFocus()
            return
        }
        val body = payload("username" to username, "password" to password)
        inProgress = true
        binding.signIn.isEnabled = false
        binding.loginStatus.setText(R.string.checking_session)
        binding.loginStatus.isVisible = true
        runNetwork({
            server.token = server.call("POST", "login", body).getString("token")
            server.call("GET", "dashboard")
        }, { data ->
            inProgress = false
            api = server
            dashboard = data
            getPreferences(MODE_PRIVATE).edit { putString("address", address) }
            binding.loginPassword.text?.clear()
            WindowCompat.getInsetsController(window, binding.root).hide(WindowInsetsCompat.Type.ime())
            showPanel()
        }, { error ->
            inProgress = false
            binding.signIn.isEnabled = true
            binding.loginStatus.text = error
        })
    }

    private fun showPanel() {
        panel = ActivityMainBinding.inflate(layoutInflater)
        showRoot(panel.root)
        panel.adminNavigation.isVisible = isAdmin()
        panel.navBarrier.setOnClickListener { navigate(Screen.BARRIER) }
        panel.navHistory.setOnClickListener { navigate(Screen.HISTORY) }
        panel.navUsers.setOnClickListener { navigate(Screen.USERS) }
        panel.navCredentials.setOnClickListener { navigate(Screen.CREDENTIALS) }
        panel.signOut.setOnClickListener {
            val current = api
            clearSession()
            if (current != null) runNetwork({ current.call("POST", "logout") }, {}, {})
        }
        navigate(Screen.BARRIER)
        showConnection()
    }

    private fun clearSession() {
        generation++
        confirmation.dismiss()
        activeDialog?.dismiss()
        polling = false
        inProgress = false
        api = null
        dashboard = null
        eventViews = null
        showLogin()
    }

    private fun showConnection() {
        val data = dashboard ?: return
        panel.profileTitle.text = getString(R.string.profile_title, data.getString("name"), data.getString("department"))
        val barrier = data.getJSONObject("barrier")
        val position = when (barrier.label("position")) {
            "ABIERTA" -> getString(R.string.barrier_position, getString(R.string.position_open))
            "CERRADA" -> getString(R.string.barrier_position, getString(R.string.position_closed))
            else -> getString(R.string.position_unknown)
        }
        val online = if (barrier.optBoolean("online")) R.string.device_online else R.string.device_offline
        showConnectionStatus(getString(online))
        panel.barrierPosition.text = position
    }

    private fun showConnectionStatus(status: String) {
        if (panel.connectionStatus.text.toString() != status) {
            panel.connectionStatus.text = status
        }
    }

    private fun refresh() {
        val client = api ?: return
        if (polling || inProgress) return
        polling = true
        runNetwork({ client.call("GET", "dashboard") }, { data ->
            polling = false
            dashboard = data
            showConnection()
            renderEvents()
        }, { error ->
            polling = false
            showConnectionStatus(getString(R.string.stale_status, error))
        })
    }

    private fun navigate(destination: Screen) {
        if (destination in setOf(Screen.USERS, Screen.CREDENTIALS) && !isAdmin()) return
        screen = destination
        panel.navBarrier.isSelected = destination == Screen.BARRIER
        panel.navHistory.isSelected = destination == Screen.HISTORY
        panel.navUsers.isSelected = destination == Screen.USERS
        panel.navCredentials.isSelected = destination == Screen.CREDENTIALS
        viewVersion++
        lastRender = null
        eventViews = null
        val host = panel.screenHost
        host.removeAllViews()
        panel.root.scrollTo(0, 0)
        when (destination) {
            Screen.BARRIER -> {
                val binding = ScreenBarrierBinding.inflate(layoutInflater, host, true)
                binding.digitalKey.setOnClickListener { order("DIGITAL") }
                binding.requestReview.setOnClickListener { order("REVISION") }
                binding.manualControls.isVisible = isAdmin()
                binding.openBarrier.setOnClickListener { order("ABRIR") }
                binding.closeBarrier.setOnClickListener { order("CERRAR") }
                eventViews = EventViews(binding.eventsList, binding.emptyEvents.root)
                renderEvents()
            }
            Screen.HISTORY -> {
                val binding = ScreenHistoryBinding.inflate(layoutInflater, host, true)
                eventViews = EventViews(binding.eventsList, binding.emptyEvents.root)
                renderEvents()
            }
            Screen.USERS -> loadUsers(ScreenUsersBinding.inflate(layoutInflater, host, true))
            Screen.CREDENTIALS -> loadCredentials(ScreenCredentialsBinding.inflate(layoutInflater, host, true))
        }
    }

    private fun renderEvents() {
        val views = eventViews ?: return
        val events = dashboard?.items("events") ?: return
        val visible = if (screen == Screen.BARRIER) {
            (events.filter { it.label("result") == "PENDIENTE" } + events.take(4))
                .distinctBy { it.getString("id") }
        } else events
        val renderKey = visible.joinToString { it.toString() }
        if (lastRender == renderKey) return
        lastRender = renderKey
        views.empty.isVisible = visible.isEmpty()
        views.list.removeAllViews()
        visible.forEach { event -> renderEvent(views.list, event) }
    }

    private fun renderEvent(list: LinearLayout, event: JSONObject) {
        val binding = RowEventBinding.inflate(layoutInflater, list, true)
        val source = event.getString("source")
        val sourceLabel = when (source) {
            "RFID" -> getString(R.string.source_rfid)
            "DIGITAL" -> getString(R.string.source_digital)
            "REVISION" -> getString(R.string.source_review)
            "MANUAL" -> getString(if (event.label("order_position") == "CERRADA") R.string.source_close else R.string.source_open)
            else -> source
        }
        val time = dateFormat.format(Date(event.getLong("created_at")))
        val result = event.getString("result")
        binding.eventSource.text = sourceLabel
        styleEventResult(binding, result)
        binding.eventActor.text = pair(event.label("actor_name", getString(R.string.unknown_actor)), time)
        val uid = event.label("uid")
        binding.eventUid.isVisible = uid.isNotBlank()
        binding.eventUid.text = getString(R.string.event_uid, uid)
        val details = listOf(eventReason(event.label("reason")), eventOrder(event.label("order_state")))
            .filter(String::isNotBlank).joinToString(" · ")
        binding.eventDetails.text = details
        binding.eventDetails.isVisible = details.isNotBlank()
        binding.decisionControls.isVisible = result == "PENDIENTE" && isAdmin()
        val id = event.getString("id")
        binding.allowAccess.setOnClickListener { decide(id, true) }
        binding.denyAccess.setOnClickListener { decide(id, false) }
    }

    private fun eventReason(code: String) = when (code) {
        "UID_SIN_ACCESO" -> getString(R.string.event_reason_no_access)
        "USUARIO_INACTIVO" -> getString(R.string.event_reason_inactive_user)
        "INACTIVO" -> getString(R.string.event_reason_inactive_credential)
        "PERDIDO" -> getString(R.string.event_reason_lost_credential)
        "BLOQUEADO" -> getString(R.string.event_reason_blocked_credential)
        else -> code
    }

    private fun eventOrder(code: String) = when (code) {
        "EN_COLA" -> getString(R.string.event_order_queued)
        "ENVIADA" -> getString(R.string.event_order_sent)
        "CONFIRMADA" -> getString(R.string.event_order_confirmed)
        "VENCIDA" -> getString(R.string.event_order_expired)
        else -> code
    }

    private enum class EventResult(val label: Int, val icon: Int, val foreground: Int, val background: Int) {
        PERMITIDO(R.string.event_allowed, R.drawable.ic_check, R.color.status_success, R.color.status_success_bg),
        DENEGADO(R.string.event_denied, R.drawable.ic_denied, R.color.status_danger, R.color.status_danger_bg),
        PENDIENTE(R.string.event_pending, R.drawable.ic_pending, R.color.status_warning, R.color.status_warning_bg),
        VENCIDO(R.string.event_expired, R.drawable.ic_pending, R.color.on_surface_variant, R.color.surface_alt)
    }

    private fun styleEventResult(binding: RowEventBinding, value: String) {
        val result = EventResult.entries.firstOrNull { it.name == value }
        binding.eventResult.apply {
            text = result?.let { getString(it.label) } ?: value
            chipIcon = ContextCompat.getDrawable(this@MainActivity, result?.icon ?: R.drawable.ic_pending)
            val color = ContextCompat.getColor(this@MainActivity, result?.foreground ?: R.color.on_surface_variant)
            setTextColor(color)
            chipIconTint = ColorStateList.valueOf(color)
            chipBackgroundColor = ContextCompat.getColorStateList(this@MainActivity, result?.background ?: R.color.surface_alt)
        }
    }

    private fun order(kind: String) {
        val body = payload("kind" to kind, "request_id" to UUID.randomUUID().toString())
        mutate(R.string.request_sent, { it.action("requests", body) }, done = ::refresh)
    }

    private fun decide(id: String, allow: Boolean) =
        mutate(R.string.decision_saved, { it.action("events/$id/decision", payload("allow" to allow)) }, done = ::refresh)

    private fun loadUsers(binding: ScreenUsersBinding) {
        val client = api ?: return
        val view = viewVersion
        binding.addUser.setOnClickListener { userDialog(null) }
        runNetwork({ client.call("GET", "users").items("items") }, { users ->
            if (view != viewVersion) return@runNetwork
            binding.listStatus.setText(R.string.empty_users)
            binding.listStatus.isVisible = users.isEmpty()
            users.forEach { user ->
                val row = RowUserBinding.inflate(layoutInflater, binding.usersList, true)
                val admin = user.getBoolean("admin")
                val role = getString(if (admin) R.string.admin_role else R.string.operator_role)
                val state = getString(if (user.getBoolean("active")) R.string.active else R.string.inactive)
                row.userTitle.text = pair(user.getString("name"), user.getString("username"))
                row.userStatus.text = pair(role, state)
                row.userActions.isVisible = !admin
                row.editUser.setOnClickListener { userDialog(user) }
                row.deleteUser.setOnClickListener { removeUser(user) }
            }
        }, { if (view == viewVersion) binding.listStatus.text = it })
    }

    private fun userDialog(user: JSONObject?) {
        val binding = DialogUserBinding.inflate(layoutInflater)
        val editing = user != null
        binding.userName.setText(user?.getString("name").orEmpty())
        binding.usernameField.isVisible = !editing
        binding.userPasswordField.hint = getString(if (editing) R.string.password_optional else R.string.password_min)
        binding.userActive.isVisible = editing
        binding.userActive.isChecked = user?.getBoolean("active") ?: true
        val view = viewVersion
        editDialog(getString(if (editing) R.string.edit_operator else R.string.add_operator), binding.root) { dialog ->
            val name = binding.userName.value()
            val username = binding.username.value()
            val password = binding.userPassword.text.toString()
            binding.userNameField.error = fieldError(name.isEmpty(), R.string.required_name)
            binding.usernameField.error = fieldError(!editing && username.isEmpty(), R.string.required_username)
            binding.userPasswordField.error = fieldError((!editing || password.isNotEmpty()) && password.length < 10,
                R.string.password_too_short)
            if (listOf(binding.userNameField, binding.usernameField, binding.userPasswordField).any { it.error != null }) {
                return@editDialog
            }
            val body = payload("name" to name)
            if (password.isNotEmpty()) body.put("password", password)
            if (user == null) body.put("username", username) else body.put("active", binding.userActive.isChecked)
            val save = {
                submitForm(dialog, binding.formError, R.string.user_saved, { client ->
                    if (user == null) client.call("POST", "users", body)
                    else client.call("PUT", "users/${user.getLong("id")}", body)
                }) {
                    if (view == viewVersion) navigate(Screen.USERS)
                }
            }
            if (user?.getBoolean("active") == true && !binding.userActive.isChecked) {
                confirmAction(R.string.deactivate_user, R.string.deactivate_user,
                    getString(R.string.deactivate_user_message, user.getString("name"))) {
                    if (dialog.isShowing) save()
                }
            } else save()
        }
    }

    private fun removeUser(user: JSONObject) {
        val view = viewVersion
        confirmAction(R.string.remove_operator, R.string.delete,
            getString(R.string.remove_operator_message, user.getString("name"))) {
            mutate(R.string.user_removed, { it.call("DELETE", "users/${user.getLong("id")}") }) {
                if (view == viewVersion) navigate(Screen.USERS)
            }
        }
    }

    private fun loadCredentials(binding: ScreenCredentialsBinding) {
        val client = api ?: return
        val view = viewVersion
        binding.addCredential.setOnClickListener { loadCredentialOwners() }
        runNetwork({ client.call("GET", "credentials").items("items") }, { credentials ->
            if (view != viewVersion) return@runNetwork
            binding.listStatus.setText(R.string.empty_credentials)
            binding.listStatus.isVisible = credentials.isEmpty()
            credentials.forEach { credential ->
                val row = RowCredentialBinding.inflate(layoutInflater, binding.credentialsList, true)
                row.credentialTitle.text = pair(credential.getString("uid"), credential.getString("kind"))
                row.credentialOwnerState.text = pair(credential.getString("owner_name"), credential.getString("state"))
                row.changeState.setOnClickListener { changeState(credential) }
            }
        }, { if (view == viewVersion) binding.listStatus.text = it })
    }

    private fun loadCredentialOwners() {
        val client = api ?: return
        val view = viewVersion
        runNetwork({ client.call("GET", "users").items("items") }, { owners ->
            if (view != viewVersion) return@runNetwork
            if (owners.isEmpty()) toast(getString(R.string.no_owners)) else credentialDialog(owners)
        }, ::toast)
    }

    private fun credentialDialog(owners: List<JSONObject>) {
        val binding = DialogCredentialBinding.inflate(layoutInflater)
        binding.credentialOwner.options(owners.map { getString(R.string.owner_option, it.getString("name"), it.getString("username")) })
        binding.credentialType.options(CredentialType.entries.map { getString(it.label) })
        binding.credentialState.options(CredentialState.entries.map { getString(it.label) })
        val view = viewVersion
        editDialog(getString(R.string.register_credential), binding.root) { dialog ->
            val uid = binding.rfidUid.value()
            if (uid.isEmpty()) {
                binding.rfidUidField.error = getString(R.string.required_uid)
                return@editDialog
            }
            binding.rfidUidField.error = null
            val body = payload(
                "uid" to uid,
                "owner_id" to owners[binding.credentialOwner.selectedItemPosition].getLong("id"),
                "kind" to CredentialType.entries[binding.credentialType.selectedItemPosition].name,
                "state" to CredentialState.entries[binding.credentialState.selectedItemPosition].name
            )
            submitForm(dialog, binding.formError, R.string.credential_saved, { it.call("POST", "credentials", body) }) {
                if (view == viewVersion) navigate(Screen.CREDENTIALS)
            }
        }
    }

    private fun changeState(credential: JSONObject) {
        val binding = DialogCredentialStateBinding.inflate(layoutInflater)
        binding.credentialState.options(CredentialState.entries.map { getString(it.label) })
        val selected = CredentialState.entries.indexOfFirst { it.name == credential.getString("state") }
        if (selected >= 0) binding.credentialState.setSelection(selected)
        val view = viewVersion
        editDialog(getString(R.string.change_state_title, credential.getString("uid")), binding.root) { dialog ->
            val state = CredentialState.entries[binding.credentialState.selectedItemPosition]
            if (state.name == credential.getString("state")) {
                dialog.dismiss()
                return@editDialog
            }
            val save = {
                submitForm(dialog, binding.formError, R.string.state_saved, { client ->
                    client.call("PUT", "credentials/${credential.getLong("id")}", payload("state" to state.name))
                }) {
                    if (view == viewVersion) navigate(Screen.CREDENTIALS)
                }
            }
            if (state == CredentialState.ACTIVO) {
                save()
            } else {
                val action = when (state) {
                    CredentialState.PERDIDO -> R.string.mark_lost
                    CredentialState.BLOQUEADO -> R.string.block_credential
                    else -> R.string.deactivate_credential
                }
                confirmAction(action, action,
                    getString(R.string.restrict_credential_message, credential.getString("uid"), getString(state.label))) {
                    if (dialog.isShowing) save()
                }
            }
        }
    }

    private fun isAdmin() = dashboard?.optBoolean("admin") == true

    private fun confirmAction(@StringRes title: Int, @StringRes action: Int, description: String, commit: () -> Unit) {
        if (inProgress || !isAdmin()) return
        val version = generation
        confirmation.show(getString(title), description, getString(action), confirmed = {
            if (version == generation && isAdmin()) commit()
        }, unavailable = { toast(getString(R.string.confirmation_unavailable)) })
    }

    private fun submitForm(
        dialog: AlertDialog,
        errorLabel: TextView,
        @StringRes message: Int,
        task: (AccessApi) -> JSONObject,
        done: () -> Unit,
    ) {
        if (inProgress || api == null) return
        errorLabel.isVisible = false
        dialog.setCancelable(false)
        val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
        save.isEnabled = false
        cancel.isEnabled = false
        mutate(message, task, failed = { error ->
            dialog.setCancelable(true)
            save.isEnabled = true
            cancel.isEnabled = true
            errorLabel.text = error
            errorLabel.isVisible = true
            errorLabel.post {
                errorLabel.requestRectangleOnScreen(Rect(0, 0, errorLabel.width, errorLabel.height))
            }
        }) {
            dialog.dismiss()
            done()
        }
    }

    private fun mutate(
        @StringRes message: Int,
        task: (AccessApi) -> JSONObject,
        failed: (String) -> Unit = ::toast,
        done: () -> Unit,
    ) {
        val client = api ?: return
        if (inProgress) return
        inProgress = true
        runNetwork({ task(client) }, {
            inProgress = false
            toast(getString(message))
            done()
        }, { error ->
            inProgress = false
            failed(error)
        })
    }

    private fun <T> runNetwork(task: () -> T, success: (T) -> Unit, failure: (String) -> Unit) {
        val version = generation
        network.execute {
            val result = runCatching(task)
            handler.post {
                if (generation != version || isFinishing || isDestroyed) return@post
                result.fold(success) { error ->
                    if (error is ApiFailure && error.status == 401 && api != null) {
                        clearSession()
                        toast(error.message.orEmpty())
                    } else {
                        failure(when (error) {
                            is ApiFailure -> error.message.orEmpty()
                            is IOException -> getString(R.string.network_error)
                            else -> getString(R.string.invalid_response)
                        })
                    }
                }
            }
        }
    }

    private fun editDialog(title: String, view: View, save: (AlertDialog) -> Unit) {
        val heading = DialogFormTitleBinding.inflate(layoutInflater)
        heading.dialogTitle.text = title
        val dialog = MaterialAlertDialogBuilder(this).setCustomTitle(heading.root).setView(view)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.save, null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { save(dialog) } }
        showDialog(dialog)
    }

    private fun showDialog(dialog: AlertDialog) {
        activeDialog?.dismiss()
        activeDialog = dialog
        dialog.setOnDismissListener { if (activeDialog == dialog) activeDialog = null }
        dialog.show()
    }

    private fun Spinner.options(labels: List<String>) {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
    }

    private fun fieldError(invalid: Boolean, @StringRes message: Int) = if (invalid) getString(message) else null

    private fun EditText.value() = text.toString().trim()
    private fun pair(first: String, second: String) = getString(R.string.dot_pair, first, second)
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
