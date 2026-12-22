package com.kidscontrol.pro

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : AppCompatActivity() {

    private val APP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private val btAdapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private lateinit var prefs: SharedPreferences
    private lateinit var dpm: DevicePolicyManager
    private lateinit var adminComp: ComponentName

    private lateinit var rootLayout: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var secretTapCount = 0
    private var clientSocket: BluetoothSocket? = null
    private var childBatText = "Ожидание по Bluetooth..."

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("KidsControlProPrefs", Context.MODE_PRIVATE)
        dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        adminComp = ComponentName(this, AdminReceiver::class.java)

        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(50, 60, 50, 40)
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#050814"), Color.parseColor("#1E1B4B"))
            )
        }
        setContentView(rootLayout)
        requestAllPermissions()

        val savedRole = prefs.getString("role", "")
        when (savedRole) {
            "parent" -> showParentDashboard()
            "child" -> {
                startChildBluetoothServer()
                startChildWatchdog()
            }
            else -> showSplashScreen()
        }
    }

    private fun requestAllPermissions() {
        val perms = mutableListOf(Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 101)
    }

    private fun getMyBatteryLevel(): Int {
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }

    private fun makeButton(text: String, colorHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(colorHex))
                cornerRadius = 32f
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.setMargins(0, 16, 0, 16)
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }

    private fun showSplashScreen() {
        rootLayout.removeAllViews()
        val title = TextView(this).apply {
            text = "🛡️ KidsControl Pro"
            textSize = 26f
            setTextColor(Color.parseColor("#38BDF8"))
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        val desc = TextView(this).apply {
            text = "Нативный Bluetooth-контроль, реальная батарея и защита от удаления"
            textSize = 14f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(0, 20, 0, 50)
        }
        rootLayout.addView(title)
        rootLayout.addView(desc)
        rootLayout.addView(makeButton("Начать настройку", "#3B82F6") {
            if (!dpm.isAdminActive(adminComp)) {
                val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                    putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComp)
                    putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Защита от удаления приложения")
                }
                startActivity(intent)
            }
            showRoleSelection()
        })
    }

    private fun showRoleSelection() {
        rootLayout.removeAllViews()
        val title = TextView(this).apply {
            text = "Чей это телефон?"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 40)
        }
        rootLayout.addView(title)
        rootLayout.addView(makeButton("👨 Я — Родитель", "#6366F1") { showParentPinSetup() })
        rootLayout.addView(makeButton("👶 Телефон Ребенка", "#10B981") {
            prefs.edit().putString("role", "child").apply()
            startChildBluetoothServer()
            startChildWatchdog()
        })
    }
    private fun showParentPinSetup() {
        rootLayout.removeAllViews()
        val title = TextView(this).apply {
            text = "Придумайте свой ПИН (4 цифры)"
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val pinInput = EditText(this).apply {
            hint = "Например: 1234"
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
            textSize = 22f
        }
        rootLayout.addView(title)
        rootLayout.addView(pinInput)
        rootLayout.addView(makeButton("Сохранить и открыть пульт", "#3B82F6") {
            val pin = pinInput.text.toString().trim()
            if (pin.length == 4) {
                prefs.edit().putString("role", "parent").putString("pin", pin).apply()
                showParentDashboard()
            } else {
                Toast.makeText(this, "Введите ровно 4 цифры!", Toast.LENGTH_SHORT).show()
            }
        })
    }

    @SuppressLint("MissingPermission")
    private fun showParentDashboard() {
        rootLayout.removeAllViews()
        val pin = prefs.getString("pin", "0000")
        val infoView = TextView(this).apply {
            text = "📱 Ваш заряд: ${getMyBatteryLevel()}%\n👶 Заряд ребенка: $childBatText\n🔑 Ваш ПИН: $pin"
            textSize = 15f
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(20, 20, 20, 30)
        }
        val delayInput = EditText(this).apply {
            hint = "Через сколько мин блок (0 = сейчас)"
            setText("0")
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
        }
        val durInput = EditText(this).apply {
            hint = "На сколько мин заблокировать"
            setText("20")
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
        }

        rootLayout.addView(infoView)
        rootLayout.addView(makeButton("🔵 Подключиться к ребенку (Bluetooth)", "#2563EB") {
            val paired = btAdapter?.bondedDevices?.toList() ?: emptyList()
            if (paired.isEmpty()) {
                Toast.makeText(this, "Сначала свяжите телефоны в настройках Bluetooth!", Toast.LENGTH_LONG).show()
                return@makeButton
            }
            val names = paired.map { it.name ?: it.address }.toTypedArray()
            AlertDialog.Builder(this).setTitle("Выберите телефон ребенка").setItems(names) { _, which ->
                connectToChildBluetooth(paired[which]) {
                    runOnUiThread {
                        infoView.text = "📱 Ваш заряд: ${getMyBatteryLevel()}%\n👶 Заряд ребенка: $childBatText\n🔑 Ваш ПИН: $pin"
                    }
                }
            }.show()
        })
        rootLayout.addView(delayInput)
        rootLayout.addView(durInput)
        rootLayout.addView(makeButton("🔒 Отправить блокировку ребенку", "#EF4444") {
            val dMin = delayInput.text.toString().toLongOrNull() ?: 0L
            val lMin = durInput.text.toString().toLongOrNull() ?: 20L
            val now = System.currentTimeMillis()
            val startTs = now + dMin * 60000
            val endTs = startTs + lMin * 60000
            sendBtCommand("LOCK|$startTs|$endTs|$pin")
        })
        rootLayout.addView(makeButton("🔓 Разблокировать сейчас", "#10B981") {
            sendBtCommand("UNLOCK|0|0|$pin")
        })
        rootLayout.addView(makeButton("Сбросить роль", "#475569") {
            prefs.edit().clear().apply()
            showSplashScreen()
        })
    }

    @SuppressLint("MissingPermission")
    private fun connectToChildBluetooth(device: BluetoothDevice, onUpdate: () -> Unit) {
        Thread {
            try {
                clientSocket?.close()
                clientSocket = device.createRfcommSocketToServiceRecord(APP_UUID)
                clientSocket?.connect()
                runOnUiThread { Toast.makeText(this, "Подключено по Bluetooth!", Toast.LENGTH_SHORT).show() }
                val input: InputStream = clientSocket!!.inputStream
                val buf = ByteArray(1024)
                while (true) {
                    val bytes = input.read(buf)
                    if (bytes > 0) {
                        val msg = String(buf, 0, bytes)
                        if (msg.startsWith("BAT:")) {
                            childBatText = msg.removePrefix("BAT:") + "%"
                            onUpdate()
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Ошибка связи Bluetooth", Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }

    private fun sendBtCommand(cmd: String) {
        Thread {
            try {
                val out: OutputStream? = clientSocket?.outputStream
                if (out != null) {
                    out.write(cmd.toByteArray())
                    runOnUiThread { Toast.makeText(this, "Команда доставлена ребенку!", Toast.LENGTH_SHORT).show() }
                } else {
                    runOnUiThread { Toast.makeText(this, "Сначала нажмите 'Подключиться к ребенку'", Toast.LENGTH_SHORT).show() }
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Связь потеряна", Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }

    @SuppressLint("MissingPermission")
    private fun startChildBluetoothServer() {
        Thread {
            try {
                val server: BluetoothServerSocket? = btAdapter?.listenUsingRfcommWithServiceRecord("KidsControlPro", APP_UUID)
                while (true) {
                    val socket = server?.accept() ?: break
                    Thread {
                        try {
                            val out = socket.outputStream
                            val inp = socket.inputStream
                            out.write("BAT:${getMyBatteryLevel()}".toByteArray())
                            val buf = ByteArray(1024)
                            while (true) {
                                val len = inp.read(buf)
                                if (len > 0) {
                                    val parts = String(buf, 0, len).split("|")
                                    if (parts[0] == "LOCK" && parts.size >= 4) {
                                        prefs.edit()
                                            .putLong("lock_start", parts[1].toLong())
                                            .putLong("lock_end", parts[2].toLong())
                                            .putString("pin", parts[3])
                                            .apply()
                                    } else if (parts[0] == "UNLOCK") {
                                        prefs.edit().putLong("lock_start", 0L).putLong("lock_end", 0L).apply()
                                    }
                                }
                            }
                        } catch (_: Exception) {}
                    }.start()
                }
            } catch (_: Exception) {}
        }.start()
    }

    private fun startChildWatchdog() {
        handler.post(object : Runnable {
            override fun run() {
                val now = System.currentTimeMillis()
                val startTs = prefs.getLong("lock_start", 0L)
                val endTs = prefs.getLong("lock_end", 0L)
                renderChildScreen(now, startTs, endTs)
                handler.postDelayed(this, 2000)
            }
        })
    }

    private fun renderChildScreen(now: Long, startTs: Long, endTs: Long) {
        rootLayout.removeAllViews()
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val isLocked = now in startTs until endTs

        if (isLocked) {
            try { startLockTask() } catch (_: Exception) {}
            val msgView = TextView(this).apply {
                text = "⛔ Твоя мама заблокировала твой телефон\n\nОткроется автоматически в ${fmt.format(Date(endTs))}\n🔋 Заряд: ${getMyBatteryLevel()}%"
                textSize = 18f
                setTextColor(Color.parseColor("#F43F5E"))
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
            }
            rootLayout.addView(msgView)
        } else {
            try { stopLockTask() } catch (_: Exception) {}
            val statusTxt = if (startTs > now) "⏳ Блокировка начнется в ${fmt.format(Date(startTs))}" else "✅ Телефон свободен (Ожидание расписания)"
            val msgView = TextView(this).apply {
                text = "👶 Режим ребенка активен\n\n$statusTxt\n🔋 Заряд: ${getMyBatteryLevel()}%"
                textSize = 16f
                setTextColor(Color.parseColor("#34D399"))
                gravity = Gravity.CENTER
            }
            rootLayout.addView(msgView)
        }

        val secretS = TextView(this).apply {
            text = "S"
            textSize = 14f
            setTextColor(Color.parseColor("#334155"))
            gravity = Gravity.CENTER
            setPadding(60, 80, 60, 20)
            setOnClickListener {
                secretTapCount++
                if (secretTapCount >= 23) {
                    secretTapCount = 0
                    askParentPinToExit()
                }
            }
        }
        rootLayout.addView(secretS)
    }

    private fun askParentPinToExit() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "Введите 4-значный ПИН родителя"
        }
        AlertDialog.Builder(this)
            .setTitle("Экстренная разблокировка")
            .setView(input)
            .setPositiveButton("Подтвердить") { _, _ ->
                val savedPin = prefs.getString("pin", "0000")
                if (input.text.toString() == savedPin) {
                    try { stopLockTask() } catch (_: Exception) {}
                    prefs.edit().clear().apply()
                    showSplashScreen()
                } else {
                    Toast.makeText(this, "Неверный ПИН-код!", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
}
