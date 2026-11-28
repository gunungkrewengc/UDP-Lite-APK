package com.udplite.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.navigation.NavigationView
import com.google.android.material.tabs.TabLayout
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var navView: NavigationView
    private lateinit var tabLayout: TabLayout
    private lateinit var panelUdp: ScrollView
    private lateinit var panelPing: ScrollView
    private lateinit var panelLog: LinearLayout

    // UDP Tab
    private lateinit var bannerConfigInfo: LinearLayout
    private lateinit var tvConfigLockBadge: TextView
    private lateinit var tvConfigNote: TextView
    private lateinit var etAccount: EditText
    private lateinit var etObfs: EditText
    private lateinit var cbEnableDns: CheckBox
    private lateinit var cbAutoPingSync: CheckBox
    private lateinit var cbKeepVpn: CheckBox
    private lateinit var cbWakeLock: CheckBox
    private lateinit var tvTweakSummary: TextView
    private lateinit var btnConnect: Button
    private lateinit var tvUdpStatus: TextView
    private lateinit var tvUdpStats: TextView
    private lateinit var tvPingSummary: TextView

    // PingIP Tab
    private lateinit var tvPingDetailStatus: TextView
    private lateinit var tvPingCounters: TextView
    private lateinit var btnPingToggle: Button
    private lateinit var btnTestAirplane: Button
    private lateinit var rgExecMode: RadioGroup
    private lateinit var rbRoot: RadioButton
    private lateinit var rbShizuku: RadioButton
    private lateinit var rbAssistant: RadioButton
    private lateinit var rgPingMethod: RadioGroup
    private lateinit var rbHttp204: RadioButton
    private lateinit var rbHttpsHead: RadioButton
    private lateinit var rbTcp443: RadioButton
    private lateinit var rgPostToggle: RadioGroup
    private lateinit var rbIpChange: RadioButton
    private lateinit var rbCooldown: RadioButton
    private lateinit var cbPauseWifi: CheckBox
    private lateinit var cbCompactLog: CheckBox
    private lateinit var etTargetPrimary: EditText
    private lateinit var etTargetBackup: EditText
    private lateinit var etInterval: EditText
    private lateinit var etTimeout: EditText
    private lateinit var etFailThreshold: EditText
    private lateinit var etAirplaneDelay: EditText
    private lateinit var etIpStabilize: EditText
    private lateinit var etIpWaitMax: EditText
    private lateinit var etCooldown: EditText
    private lateinit var etAntiLoopLimit: EditText
    private lateinit var etAntiLoopCooldown: EditText

    // Log Tab
    private lateinit var tvLog: TextView
    private lateinit var svLog: ScrollView
    private var logFilter = LogBus.CAT_ALL
    private var lastLogHash = 0

    // Pending export options for SAF
    private var pendingExportOptions: ConfigCrypto.ExportOptions? = null

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        runOnUiThread {
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                toast("Izin Shizuku disetujui!")
                LogBus.add("Izin Shizuku berhasil diberikan", LogBus.CAT_PING)
            } else {
                toast("Izin Shizuku ditolak")
            }
        }
    }

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread {
            LogBus.add("Binder Shizuku terdeteksi aktif", LogBus.CAT_PING)
        }
    }

    @Volatile private var cachedCellIp: String = "-"
    private var uiTickCount = 0
    private val handler = Handler(Looper.getMainLooper())
    private val uiTicker = object : Runnable {
        override fun run() {
            refreshLiveUi()
            handler.postDelayed(this, 1000)
        }
    }

    private val vpnPermLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) startVpnService()
        else toast("Izin VPN ditolak")
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val openConfigLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) importConfigFromUri(uri)
    }

    private val saveConfigLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        val opt = pendingExportOptions
        if (uri != null && opt != null) {
            exportConfigToUri(uri, opt)
        }
        pendingExportOptions = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupToolbarAndDrawer()
        setupTabs()
        setupActions()
        loadAllFields()
        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermListener)
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
        } catch (_: Throwable) {}

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun bindViews() {
        drawerLayout = findViewById(R.id.drawerLayout)
        navView = findViewById(R.id.navView)
        tabLayout = findViewById(R.id.tabLayout)
        panelUdp = findViewById(R.id.panelUdp)
        panelPing = findViewById(R.id.panelPing)
        panelLog = findViewById(R.id.panelLog)

        bannerConfigInfo = findViewById(R.id.bannerConfigInfo)
        tvConfigLockBadge = findViewById(R.id.tvConfigLockBadge)
        tvConfigNote = findViewById(R.id.tvConfigNote)
        etAccount = findViewById(R.id.etAccount)
        etObfs = findViewById(R.id.etObfs)
        cbEnableDns = findViewById(R.id.cbEnableDns)
        cbAutoPingSync = findViewById(R.id.cbAutoPingSync)
        cbKeepVpn = findViewById(R.id.cbKeepVpn)
        cbWakeLock = findViewById(R.id.cbWakeLock)
        tvTweakSummary = findViewById(R.id.tvTweakSummary)
        btnConnect = findViewById(R.id.btnConnect)
        tvUdpStatus = findViewById(R.id.tvUdpStatus)
        tvUdpStats = findViewById(R.id.tvUdpStats)
        tvPingSummary = findViewById(R.id.tvPingSummary)

        tvPingDetailStatus = findViewById(R.id.tvPingDetailStatus)
        tvPingCounters = findViewById(R.id.tvPingCounters)
        btnPingToggle = findViewById(R.id.btnPingToggle)
        btnTestAirplane = findViewById(R.id.btnTestAirplane)
        rgExecMode = findViewById(R.id.rgExecMode)
        rbRoot = findViewById(R.id.rbRoot)
        rbShizuku = findViewById(R.id.rbShizuku)
        rbAssistant = findViewById(R.id.rbAssistant)
        rgPingMethod = findViewById(R.id.rgPingMethod)
        rbHttp204 = findViewById(R.id.rbHttp204)
        rbHttpsHead = findViewById(R.id.rbHttpsHead)
        rbTcp443 = findViewById(R.id.rbTcp443)
        rgPostToggle = findViewById(R.id.rgPostToggle)
        rbIpChange = findViewById(R.id.rbIpChange)
        rbCooldown = findViewById(R.id.rbCooldown)
        cbPauseWifi = findViewById(R.id.cbPauseWifi)
        cbCompactLog = findViewById(R.id.cbCompactLog)
        etTargetPrimary = findViewById(R.id.etTargetPrimary)
        etTargetBackup = findViewById(R.id.etTargetBackup)
        etInterval = findViewById(R.id.etInterval)
        etTimeout = findViewById(R.id.etTimeout)
        etFailThreshold = findViewById(R.id.etFailThreshold)
        etAirplaneDelay = findViewById(R.id.etAirplaneDelay)
        etIpStabilize = findViewById(R.id.etIpStabilize)
        etIpWaitMax = findViewById(R.id.etIpWaitMax)
        etCooldown = findViewById(R.id.etCooldown)
        etAntiLoopLimit = findViewById(R.id.etAntiLoopLimit)
        etAntiLoopCooldown = findViewById(R.id.etAntiLoopCooldown)

        tvLog = findViewById(R.id.tvLog)
        svLog = findViewById(R.id.svLog)
    }

    private fun setupToolbarAndDrawer() {
        findViewById<ImageButton>(R.id.btnMenu).setOnClickListener {
            drawerLayout.openDrawer(GravityCompat.START)
        }
        findViewById<ImageButton>(R.id.btnTweakTop).setOnClickListener {
            showUdpTweakDialog()
        }
        findViewById<ImageButton>(R.id.btnMore).setOnClickListener { v ->
            val popup = PopupMenu(this, v)
            popup.menu.add(0, 1, 0, "ShareNet (Hotspot / PSS)")
            popup.menu.add(0, 2, 1, "UDP Tweak Settings")
            popup.menu.add(0, 3, 2, "DNS Custom")
            popup.menu.add(0, 4, 3, "VPN Settings (MTU & Filter)")
            popup.menu.add(0, 5, 4, "Mobile IP Hunter")
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> showShareNetDialog()
                    2 -> showUdpTweakDialog()
                    3 -> showDnsCustomDialog()
                    4 -> showVpnSettingsDialog()
                    5 -> showIpHunterDialog()
                }
                true
            }
            popup.show()
        }

        navView.setNavigationItemSelectedListener { item ->
            drawerLayout.closeDrawer(GravityCompat.START)
            when (item.itemId) {
                R.id.nav_udp_tweak -> showUdpTweakDialog()
                R.id.nav_vpn_settings -> showVpnSettingsDialog()
                R.id.nav_sharenet -> showShareNetDialog()
                R.id.nav_dns_custom -> showDnsCustomDialog()
                R.id.nav_ip_hunter -> showIpHunterDialog()
                R.id.nav_apn -> openApnSettings()
                R.id.nav_battery -> requestBatteryOptimization()
                R.id.nav_about -> showAboutDialog()
            }
            true
        }
    }

    private fun setupTabs() {
        tabLayout.addTab(tabLayout.newTab().setText("UDP"))
        tabLayout.addTab(tabLayout.newTab().setText("PINGIP"))
        tabLayout.addTab(tabLayout.newTab().setText("LOG"))
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                panelUdp.visibility = if (tab.position == 0) View.VISIBLE else View.GONE
                panelPing.visibility = if (tab.position == 1) View.VISIBLE else View.GONE
                panelLog.visibility = if (tab.position == 2) View.VISIBLE else View.GONE
                if (tab.position == 2) {
                    lastLogHash = 0
                    refreshLiveUi()
                }
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
    }

    private fun setupActions() {
        tvTweakSummary.setOnClickListener { showUdpTweakDialog() }

        btnConnect.setOnClickListener {
            saveUdpFields()
            savePingFields()
            if (UdpVpnService.isRunning) {
                startService(Intent(this, UdpVpnService::class.java).apply {
                    action = UdpVpnService.ACTION_STOP
                })
            } else {
                val cfg = UdpConfig.load(this)
                if (cfg.isExpired()) {
                    toast("Config sudah kedaluwarsa (${cfg.configExpireDate})")
                    return@setOnClickListener
                }
                if (cfg.parseAccount() == null) {
                    toast("Isi akun host:port@user:pass terlebih dahulu")
                    return@setOnClickListener
                }
                val prep = VpnService.prepare(this)
                if (prep != null) vpnPermLauncher.launch(prep) else startVpnService()
            }
        }

        btnPingToggle.setOnClickListener {
            savePingFields()
            if (PingService.isRunning) {
                startService(Intent(this, PingService::class.java).apply { action = PingService.ACTION_STOP })
            } else {
                val pi = Intent(this, PingService::class.java).apply { action = PingService.ACTION_START }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(pi) else startService(pi)
            }
        }

        btnTestAirplane.setOnClickListener {
            savePingFields()
            startService(Intent(this, PingService::class.java).apply { action = PingService.ACTION_TEST_AIRPLANE })
            toast("Menjalankan tes Mode Pesawat...")
        }

        findViewById<Button>(R.id.btnSavePing).setOnClickListener {
            savePingFields()
            toast("Setting PingIP v4.7 disimpan")
        }

        findViewById<Button>(R.id.btnShizukuPerm).setOnClickListener {
            try {
                if (!Shizuku.pingBinder()) {
                    try { rikka.shizuku.ShizukuProvider.requestBinderForNonProviderProcess(applicationContext) } catch (_: Throwable) {}
                }
                if (!Shizuku.pingBinder()) {
                    toast("Binder Shizuku belum diterima. Buka app Shizuku dulu lalu coba lagi.")
                } else if (Shizuku.isPreV11()) {
                    toast("Versi Shizuku terlalu lama (minimal v11+)")
                } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    toast("Shizuku aktif & izin sudah diberikan!")
                } else if (Shizuku.shouldShowRequestPermissionRationale()) {
                    toast("Beri izin UDP Lite di menu Authorized apps pada aplikasi Shizuku")
                } else {
                    Shizuku.requestPermission(100)
                }
            } catch (e: Throwable) {
                toast("Shizuku error: ${e.message}")
            }
        }

        findViewById<Button>(R.id.btnAssistantSet).setOnClickListener {
            PingAssistantService.openAssistantSettings(this)
        }

        // Log Filters
        findViewById<Button>(R.id.btnFilterAll).setOnClickListener { setLogFilter(LogBus.CAT_ALL) }
        findViewById<Button>(R.id.btnFilterUdp).setOnClickListener { setLogFilter(LogBus.CAT_UDP) }
        findViewById<Button>(R.id.btnFilterPing).setOnClickListener { setLogFilter(LogBus.CAT_PING) }
        findViewById<Button>(R.id.btnFilterPss).setOnClickListener { setLogFilter(LogBus.CAT_PSS) }
        findViewById<Button>(R.id.btnClearLog).setOnClickListener {
            LogBus.clear()
            tvLog.text = ""
            lastLogHash = 0
        }

        // FAB (+) Open / Save / Clear Config
        findViewById<FloatingActionButton>(R.id.fabConfig).setOnClickListener {
            val items = arrayOf("Open Config (.udpl)", "Save Config (.udpl)", "Clear / Reset Config")
            AlertDialog.Builder(this)
                .setTitle("Config (.udpl)")
                .setItems(items) { _, which ->
                    when (which) {
                        0 -> openConfigLauncher.launch(arrayOf("*/*"))
                        1 -> showSaveConfigDialog()
                        2 -> confirmClearConfig()
                    }
                }
                .show()
        }
    }

    private fun setLogFilter(cat: String) {
        logFilter = cat
        lastLogHash = 0
        refreshLiveUi()
    }

    private fun startVpnService() {
        val intent = Intent(this, UdpVpnService::class.java).apply { action = UdpVpnService.ACTION_START }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }

    private fun showUdpTweakDialog() {
        val cfg = UdpConfig.load(this)
        if (cfg.lockedTweak) {
            toast("UDP Tweak dikunci oleh pembuat config (.udpl)")
            return
        }
        val view = layoutInflater.inflate(R.layout.dialog_udp_tweak, null)
        val etBuf = view.findViewById<EditText>(R.id.etDlgBuffer)
        val cbMbit = view.findViewById<CheckBox>(R.id.cbDlgMbit)
        val cbMByte = view.findViewById<CheckBox>(R.id.cbDlgMByte)
        val etTx = view.findViewById<EditText>(R.id.etDlgTx)
        val etRx = view.findViewById<EditText>(R.id.etDlgRx)
        val btnApply = view.findViewById<Button>(R.id.btnDlgApplyTweak)

        etBuf.setText(cfg.bufferSizeMb.toString())
        cbMbit.isChecked = !cfg.isMByte
        cbMByte.isChecked = cfg.isMByte
        etTx.setText(cfg.txValue.toString())
        etRx.setText(cfg.rxValue.toString())

        cbMbit.setOnClickListener {
            cbMbit.isChecked = true
            cbMByte.isChecked = false
        }
        cbMByte.setOnClickListener {
            cbMByte.isChecked = true
            cbMbit.isChecked = false
        }

        val dlg = AlertDialog.Builder(this).setView(view).create()
        btnApply.setOnClickListener {
            val updated = UdpConfig.load(this).copy(
                bufferSizeMb = etBuf.text.toString().toIntOrNull()?.coerceIn(1, 64) ?: 2,
                isMByte = cbMByte.isChecked,
                txValue = etTx.text.toString().toIntOrNull()?.coerceIn(1, 2000) ?: 40,
                rxValue = etRx.text.toString().toIntOrNull()?.coerceIn(1, 2000) ?: 40
            )
            UdpConfig.save(this, updated)
            tvTweakSummary.text = updated.tweakSummary()
            toast("UDP Tweak diterapkan")
            dlg.dismiss()
        }
        dlg.show()
    }

    private fun showShareNetDialog() {
        val cfg = UdpConfig.load(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
        }
        val cbP2p = CheckBox(this).apply {
            text = "Wifi Direct P2P (Root)"
            isChecked = cfg.shareWifiDirectRoot
        }
        val cbHotspot = CheckBox(this).apply {
            text = "Tether/Hotspot (Root)"
            isChecked = cfg.shareHotspotRoot
        }
        val cbPss = CheckBox(this).apply {
            text = "Proxy Socket Server (Non-Root / LAN)"
            isChecked = cfg.shareProxyServer
        }
        val cbPssLog = CheckBox(this).apply {
            text = "Enable Log (PSS)"
            isChecked = cfg.shareProxyLog
        }
        val tvPort = TextView(this).apply {
            text = "Port PSS (IP LAN: ${NetworkUtils.getLocalLanIpv4()})"
            setPadding(0, 16, 0, 4)
        }
        val etPort = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(cfg.shareProxyPort.toString())
        }
        box.addView(cbP2p)
        box.addView(cbHotspot)
        box.addView(cbPss)
        box.addView(cbPssLog)
        box.addView(tvPort)
        box.addView(etPort)

        AlertDialog.Builder(this)
            .setTitle("ShareNet")
            .setView(box)
            .setPositiveButton("Simpan") { _, _ ->
                val updated = UdpConfig.load(this).copy(
                    shareWifiDirectRoot = cbP2p.isChecked,
                    shareHotspotRoot = cbHotspot.isChecked,
                    shareProxyServer = cbPss.isChecked,
                    shareProxyLog = cbPssLog.isChecked,
                    shareProxyPort = etPort.text.toString().toIntOrNull()?.coerceIn(1024, 65535) ?: 7071
                )
                UdpConfig.save(this, updated)
                if (UdpVpnService.isRunning) {
                    startService(Intent(this, UdpVpnService::class.java).apply {
                        action = UdpVpnService.ACTION_REFRESH_SHARENET
                    })
                }
                toast("ShareNet diperbarui")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showDnsCustomDialog() {
        val cfg = UdpConfig.load(this)
        if (cfg.lockedTweak) {
            toast("DNS dikunci oleh pembuat config (.udpl)")
            return
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val et1 = EditText(this).apply {
            hint = "DNS 1 (Default Google: 8.8.8.8)"
            setText(cfg.dnsPrimary)
        }
        val et2 = EditText(this).apply {
            hint = "DNS 2 (Default Google: 8.8.4.4)"
            setText(cfg.dnsSecondary)
        }
        box.addView(TextView(this).apply { text = "Primary DNS" })
        box.addView(et1)
        box.addView(TextView(this).apply { text = "Secondary DNS" })
        box.addView(et2)

        AlertDialog.Builder(this)
            .setTitle("DNS Custom")
            .setView(box)
            .setPositiveButton("Simpan") { _, _ ->
                val updated = UdpConfig.load(this).copy(
                    dnsPrimary = et1.text.toString().trim().ifEmpty { "8.8.8.8" },
                    dnsSecondary = et2.text.toString().trim()
                )
                UdpConfig.save(this, updated)
                toast("DNS disimpan")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showVpnSettingsDialog() {
        val cfg = UdpConfig.load(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etMtu = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(cfg.mtu.toString())
        }
        val btnApps = Button(this).apply {
            text = "Filter Aplikasi Bypass (${cfg.excludedApps.size} dipilih)"
            setOnClickListener { showSplitTunnelDialog() }
        }
        box.addView(TextView(this).apply { text = "MTU (Default HTTP Custom: 1500)" })
        box.addView(etMtu)
        box.addView(btnApps)

        AlertDialog.Builder(this)
            .setTitle("VPN Settings")
            .setView(box)
            .setPositiveButton("Simpan") { _, _ ->
                val updated = UdpConfig.load(this).copy(
                    mtu = etMtu.text.toString().toIntOrNull()?.coerceIn(1200, 1500) ?: 1500
                )
                UdpConfig.save(this, updated)
                tvTweakSummary.text = updated.tweakSummary()
                toast("VPN Settings disimpan")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showSplitTunnelDialog() {
        val cfg = UdpConfig.load(this)
        val pm = packageManager
        val apps = pm.getInstalledApplications(0)
            .filter { it.packageName != packageName && pm.getLaunchIntentForPackage(it.packageName) != null }
            .sortedBy { pm.getApplicationLabel(it).toString().lowercase() }

        val labels = apps.map { "${pm.getApplicationLabel(it)}\n(${it.packageName})" }.toTypedArray()
        val selected = BooleanArray(apps.size) { cfg.excludedApps.contains(apps[it].packageName) }

        AlertDialog.Builder(this)
            .setTitle("Bypass VPN (Split Tunneling)")
            .setMultiChoiceItems(labels, selected) { _, which, isChecked ->
                selected[which] = isChecked
            }
            .setPositiveButton("Simpan") { _, _ ->
                val newSet = mutableSetOf<String>()
                for (i in apps.indices) {
                    if (selected[i]) newSet.add(apps[i].packageName)
                }
                UdpConfig.save(this, UdpConfig.load(this).copy(excludedApps = newSet))
                toast("${newSet.size} aplikasi di-bypass dari VPN")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showIpHunterDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val tvIp = TextView(this).apply {
            text = "IP Seluler Saat Ini: ${NetworkUtils.getCellularIpv4()}"
            textSize = 14f
        }
        val etPrefix = EditText(this).apply {
            hint = "Prefix target, pisah koma (mis. 10.10,100.64)"
        }
        box.addView(tvIp)
        box.addView(etPrefix)

        AlertDialog.Builder(this)
            .setTitle("Mobile IP Hunter")
            .setView(box)
            .setPositiveButton("Mulai Hunt") { _, _ ->
                val pref = etPrefix.text.toString().trim()
                if (pref.isEmpty()) {
                    toast("Isi prefix IP dulu")
                    return@setPositiveButton
                }
                savePingFields()
                startService(Intent(this, PingService::class.java).apply {
                    action = PingService.ACTION_HUNT_IP
                    putExtra(PingService.EXTRA_PREFIXES, pref)
                })
                toast("IP Hunter berjalan (cek tab LOG)")
            }
            .setNeutralButton("Stop Hunt") { _, _ ->
                startService(Intent(this, PingService::class.java).apply { action = PingService.ACTION_STOP_HUNT })
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showSaveConfigDialog() {
        saveUdpFields()
        savePingFields()
        val cfg = UdpConfig.load(this)
        if (cfg.lockedAccount) {
            toast("Config terkunci tidak dapat diekspor ulang!")
            return
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etName = EditText(this).apply {
            hint = "Nama file (tanpa .udpl)"
            setText("udp_config")
        }
        val cbLockAcc = CheckBox(this).apply {
            text = "Lock Akun & Server (Anti-Intip & Anti-Edit)"
            isChecked = false
        }
        val cbLockTweak = CheckBox(this).apply {
            text = "Lock UDP Tweak & DNS"
            isChecked = false
        }
        val cbIncludePing = CheckBox(this).apply {
            text = "Sertakan Setting PingIP v4.7"
            isChecked = true
        }
        val etExpire = EditText(this).apply {
            hint = "Expired Date opsional (YYYY-MM-DD)"
        }
        val etNote = EditText(this).apply {
            hint = "Catatan / Note opsional"
        }

        box.addView(TextView(this).apply { text = "Nama File" })
        box.addView(etName)
        box.addView(cbLockAcc)
        box.addView(cbLockTweak)
        box.addView(cbIncludePing)
        box.addView(etExpire)
        box.addView(etNote)

        AlertDialog.Builder(this)
            .setTitle("Save Config (.udpl)")
            .setView(box)
            .setPositiveButton("Simpan File") { _, _ ->
                val rawName = etName.text.toString().trim().ifEmpty { "udp_config" }
                val fileName = if (rawName.endsWith(".udpl")) rawName else "$rawName.udpl"
                pendingExportOptions = ConfigCrypto.ExportOptions(
                    lockAccount = cbLockAcc.isChecked,
                    lockTweak = cbLockTweak.isChecked,
                    includePingIp = cbIncludePing.isChecked,
                    note = etNote.text.toString().trim(),
                    expireDate = etExpire.text.toString().trim()
                )
                saveConfigLauncher.launch(fileName)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun exportConfigToUri(uri: Uri, opt: ConfigCrypto.ExportOptions) {
        try {
            val content = ConfigCrypto.exportConfig(UdpConfig.load(this), PingConfig.load(this), opt)
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
            }
            val mode = if (opt.lockAccount || opt.lockTweak) "TERKUNCI (AES-256)" else "TERBUKA (Tidak Dikunci)"
            toast("Config berhasil disimpan ($mode)")
            LogBus.add("Config disimpan ($mode)", LogBus.CAT_UDP)
        } catch (e: Exception) {
            toast("Gagal menyimpan config: ${e.message}")
        }
    }

    private fun importConfigFromUri(uri: Uri) {
        try {
            val text = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: error("File kosong")
            val result = ConfigCrypto.importConfig(text, UdpConfig.load(this), PingConfig.load(this))
            UdpConfig.save(this, result.udpConfig)
            result.pingConfig?.let { PingConfig.save(this, it) }
            loadAllFields()
            val status = if (result.isLocked) "Config Terkunci dimuat" else "Config Terbuka dimuat"
            toast(status)
            LogBus.add(status, LogBus.CAT_UDP)
        } catch (e: Exception) {
            toast("Config rusak / tidak valid: ${e.message}")
        }
    }

    private fun confirmClearConfig() {
        AlertDialog.Builder(this)
            .setTitle("Clear / Reset Config")
            .setMessage("Hapus akun & buka kunci config saat ini untuk mulai dari kosong?")
            .setPositiveButton("Reset") { _, _ ->
                if (UdpVpnService.isRunning) {
                    startService(Intent(this, UdpVpnService::class.java).apply { action = UdpVpnService.ACTION_STOP })
                }
                UdpConfig.clearConfig(this)
                loadAllFields()
                toast("Config dibersihkan")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun openApnSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APN_SETTINGS))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_DATA_ROAMING_SETTINGS))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
    }

    private fun requestBatteryOptimization() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            toast("Battery Optimization sudah diabaikan (Whitelist aktif)")
            return
        }
        try {
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(i)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun showAboutDialog() {
        AlertDialog.Builder(this)
            .setTitle("UDP Lite v1.0.5 + PingIP v4.7")
            .setMessage(
                "Aplikasi gabungan super ringan bebas iklan:\n\n" +
                    "• Engine UDP: Hysteria v1.3.5 Core (MTU 1500 standar)\n" +
                    "• TUN Router: hev-socks5-tunnel (JNI Turbo 64KB TCP / 512KB UDP)\n" +
                    "• Auto Airplane: PingIP v4.7 (Hard-Timeout + NetworkCallback)\n" +
                    "• Config: Format .udpl (Open / Lock AES-256-GCM)\n" +
                    "• ShareNet: Hotspot Root, P2P Root & Proxy Socket Server"
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun loadAllFields() {
        val u = UdpConfig.load(this)
        if (u.lockedAccount) {
            etAccount.setText("•••••••••••• (Config Terkunci)")
            etAccount.isEnabled = false
            etAccount.isFocusable = false
            etObfs.setText(if (u.obfs.isNotEmpty()) "•••••• (Terkunci)" else "")
            etObfs.isEnabled = false
            etObfs.isFocusable = false
        } else {
            etAccount.isEnabled = true
            etAccount.isFocusable = true
            etAccount.isFocusableInTouchMode = true
            etAccount.setText(u.account)
            etObfs.isEnabled = true
            etObfs.isFocusable = true
            etObfs.isFocusableInTouchMode = true
            etObfs.setText(u.obfs)
        }

        if (u.lockedAccount || u.lockedTweak || u.configNote.isNotEmpty() || u.configExpireDate.isNotEmpty()) {
            bannerConfigInfo.visibility = View.VISIBLE
            val badges = mutableListOf<String>()
            if (u.lockedAccount) badges.add("AKUN TERKUNCI")
            if (u.lockedTweak) badges.add("TWEAK TERKUNCI")
            if (u.configExpireDate.isNotEmpty()) badges.add("EXP: ${u.configExpireDate}")
            tvConfigLockBadge.text = if (badges.isEmpty()) "INFO CONFIG" else badges.joinToString(" • ")
            tvConfigNote.text = u.configNote.ifEmpty { "Config .udpl aktif" }
        } else {
            bannerConfigInfo.visibility = View.GONE
        }

        cbEnableDns.isChecked = u.enableDns
        cbEnableDns.isEnabled = !u.lockedTweak
        cbAutoPingSync.isChecked = u.autoSyncPingIp
        cbKeepVpn.isChecked = u.keepVpnService
        cbWakeLock.isChecked = u.wakeLock
        tvTweakSummary.text = u.tweakSummary()

        val p = PingConfig.load(this)
        when (p.execMode) {
            PingConfig.MODE_SHIZUKU -> rbShizuku.isChecked = true
            PingConfig.MODE_ASSISTANT -> rbAssistant.isChecked = true
            else -> rbRoot.isChecked = true
        }
        when (p.pingMethod) {
            PingConfig.PING_HTTPS_HEAD -> rbHttpsHead.isChecked = true
            PingConfig.PING_TCP_443 -> rbTcp443.isChecked = true
            else -> rbHttp204.isChecked = true
        }
        if (p.postToggleMode == PingConfig.POST_COOLDOWN) rbCooldown.isChecked = true else rbIpChange.isChecked = true
        cbPauseWifi.isChecked = p.pauseOnWifi
        cbCompactLog.isChecked = p.compactLog
        etTargetPrimary.setText(p.targetPrimary)
        etTargetBackup.setText(p.targetBackup)
        etInterval.setText(p.intervalSec.toString())
        etTimeout.setText(p.timeoutSec.toString())
        etFailThreshold.setText(p.failThreshold.toString())
        etAirplaneDelay.setText(p.airplaneDelaySec.toString())
        etIpStabilize.setText(p.ipStabilizeSec.toString())
        etIpWaitMax.setText(p.ipWaitMaxSec.toString())
        etCooldown.setText(p.cooldownSec.toString())
        etAntiLoopLimit.setText(p.antiLoopLimit.toString())
        etAntiLoopCooldown.setText(p.antiLoopCooldownSec.toString())
    }

    private fun saveUdpFields() {
        val old = UdpConfig.load(this)
        val updated = old.copy(
            account = if (old.lockedAccount) old.account else etAccount.text.toString().trim(),
            obfs = if (old.lockedAccount) old.obfs else etObfs.text.toString().trim(),
            enableDns = if (old.lockedTweak) old.enableDns else cbEnableDns.isChecked,
            autoSyncPingIp = cbAutoPingSync.isChecked,
            keepVpnService = cbKeepVpn.isChecked,
            wakeLock = cbWakeLock.isChecked
        )
        UdpConfig.save(this, updated)
    }

    private fun savePingFields() {
        val old = PingConfig.load(this)
        val execMode = when (rgExecMode.checkedRadioButtonId) {
            R.id.rbShizuku -> PingConfig.MODE_SHIZUKU
            R.id.rbAssistant -> PingConfig.MODE_ASSISTANT
            else -> PingConfig.MODE_ROOT
        }
        val pingMethod = when (rgPingMethod.checkedRadioButtonId) {
            R.id.rbHttpsHead -> PingConfig.PING_HTTPS_HEAD
            R.id.rbTcp443 -> PingConfig.PING_TCP_443
            else -> PingConfig.PING_HTTP_204
        }
        val postMode = if (rgPostToggle.checkedRadioButtonId == R.id.rbCooldown) {
            PingConfig.POST_COOLDOWN
        } else {
            PingConfig.POST_IP_CHANGE
        }
        val updated = old.copy(
            execMode = execMode,
            pingMethod = pingMethod,
            postToggleMode = postMode,
            pauseOnWifi = cbPauseWifi.isChecked,
            compactLog = cbCompactLog.isChecked,
            targetPrimary = etTargetPrimary.text.toString().trim().ifEmpty { "cp.cloudflare.com/generate_204" },
            targetBackup = etTargetBackup.text.toString().trim(),
            intervalSec = etInterval.text.toString().toDoubleOrNull() ?: old.intervalSec,
            timeoutSec = etTimeout.text.toString().toDoubleOrNull() ?: old.timeoutSec,
            failThreshold = etFailThreshold.text.toString().toIntOrNull() ?: old.failThreshold,
            airplaneDelaySec = etAirplaneDelay.text.toString().toDoubleOrNull() ?: old.airplaneDelaySec,
            ipStabilizeSec = etIpStabilize.text.toString().toDoubleOrNull() ?: old.ipStabilizeSec,
            ipWaitMaxSec = etIpWaitMax.text.toString().toDoubleOrNull() ?: old.ipWaitMaxSec,
            cooldownSec = etCooldown.text.toString().toDoubleOrNull() ?: old.cooldownSec,
            antiLoopLimit = etAntiLoopLimit.text.toString().toIntOrNull() ?: old.antiLoopLimit,
            antiLoopCooldownSec = etAntiLoopCooldown.text.toString().toDoubleOrNull() ?: old.antiLoopCooldownSec
        )
        PingConfig.save(this, updated)
    }

    override fun onResume() {
        super.onResume()
        handler.post(uiTicker)
    }

    override fun onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
            Shizuku.removeBinderReceivedListener(shizukuBinderListener)
        } catch (_: Throwable) {}
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(uiTicker)
        saveUdpFields()
        savePingFields()
    }

    private fun refreshLiveUi() {
        uiTickCount++
        val vpnOn = UdpVpnService.isRunning
        btnConnect.text = if (vpnOn) "DISCONNECT" else "CONNECT"
        btnConnect.setTextColor(
            ContextCompat.getColor(this, if (vpnOn) R.color.accent_red else R.color.text_primary)
        )
        tvUdpStatus.text = "VPN: ${UdpVpnService.statusText}"
        val (tx, rx) = UdpVpnService.getTrafficStats()
        tvUdpStats.text = "TX: ${fmtBytes(tx)}  |  RX: ${fmtBytes(rx)}"

        if (!PingService.isRunning && (uiTickCount == 1 || uiTickCount % 3 == 0)) {
            Thread { cachedCellIp = NetworkUtils.getCellularIpv4() }.start()
        }
        val ipNow = if (PingService.isRunning) PingService.currentIp else cachedCellIp
        tvPingSummary.text = "PingIP: ${PingService.statusText}  |  IP: $ipNow"
        tvPingDetailStatus.text = "PingIP v4.7: ${PingService.statusText}"
        tvPingCounters.text = "IP Seluler: $ipNow | Gagal: ${PingService.failCount} | Toggle: ${PingService.toggleCount}"
        btnPingToggle.text = if (PingService.isRunning) "STOP PINGIP" else "MULAI PINGIP"

        if (panelLog.visibility == View.VISIBLE) {
            val dump = LogBus.dump(logFilter)
            val h = dump.hashCode()
            if (h != lastLogHash) {
                lastLogHash = h
                tvLog.text = dump
                svLog.post { svLog.fullScroll(View.FOCUS_DOWN) }
            }
        }
    }

    private fun fmtBytes(b: Long): String {
        return when {
            b >= 1024L * 1024L * 1024L -> String.format("%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
            b >= 1024L * 1024L -> String.format("%.2f MB", b / (1024.0 * 1024.0))
            b >= 1024L -> String.format("%.1f KB", b / 1024.0)
            else -> "$b B"
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
