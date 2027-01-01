package com.example.ui.main

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.MXDosBoxApplication
import com.example.R
import com.example.data.db.DosProfileEntity
import com.example.data.db.RecentEntryEntity
import com.example.data.mgc.MgcExportAssetSelection
import com.example.data.mgc.MgcFilenameUtil
import com.example.databinding.ActivityMainBinding
import com.example.nativebridge.NativeBridge
import com.example.ui.about.AboutActivity
import com.example.ui.common.SystemBarInsetsHelper
import com.example.ui.config.ConfigEditorActivity
import com.example.ui.diagnostics.DiagnosticsActivity
import com.example.ui.drives.DriveManagerActivity
import com.example.ui.emulator.EmulatorActivity
import com.example.ui.mgc.MgcUiHelper
import com.example.ui.profile.ProfileEditorActivity
import com.example.ui.profile.ProfileValidationActivity
import com.example.ui.settings.SettingsActivity
import com.example.ui.wizard.SetupWizardActivity
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val app by lazy { application as MXDosBoxApplication }
    private val repo by lazy { app.container.repository }
    private val prefs by lazy { app.container.preferences }

    private lateinit var profileAdapter: ProfileAdapter
    private lateinit var recentAdapter: RecentAdapter

    private var currentTab = 0 // 0=All, 1=Favourites, 2=Recent
    private var searchQuery = ""
    private var sortOrder = "name"
    private var allProfilesCache: List<DosProfileEntity> = emptyList()
    private var recentCache: List<RecentEntryEntity> = emptyList()
    private var pendingExportProfile: DosProfileEntity? = null
    private var pendingMgcExportProfile: DosProfileEntity? = null
    private var pendingMgcExportAssets: List<MgcExportAssetSelection> = emptyList()

    private val importMgcLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            MgcUiHelper.startImportFlow(
                activity = this,
                uri = uri,
                mgcRepo = app.container.mgcRepository,
                prefs = prefs,
                storage = app.container.storageManager
            )
        }
    }

    private val exportMgcLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument(MgcFilenameUtil.MGC_MIME_TYPE)
    ) { uri: Uri? ->
        val profile = pendingMgcExportProfile ?: return@registerForActivityResult
        val assets = pendingMgcExportAssets
        pendingMgcExportProfile = null
        pendingMgcExportAssets = emptyList()
        if (uri != null) {
            MgcUiHelper.executeExportToUri(
                activity = this,
                profile = profile,
                destUri = uri,
                selectedAssets = assets,
                mgcRepo = app.container.mgcRepository
            )
        }
    }

    private val exportAllMgcTreeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            MgcUiHelper.executeExportAll(
                activity = this,
                treeUri = uri,
                mgcRepo = app.container.mgcRepository
            )
        }
    }

    private val importConfLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            lifecycleScope.launch {
                val info = app.container.storageManager.queryFileInfo(uri)
                val res = app.container.storageManager.readTextFromUri(uri)
                res.onSuccess { text ->
                    val name = info.displayName.removeSuffix(".conf").ifBlank { "Imported Profile" }
                    repo.importConfigAsProfile(name, text)
                    Toast.makeText(this@MainActivity, R.string.msg_conf_imported, Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.msg_operation_failed, err.message ?: "unknown"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private val exportConfLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        val profile = pendingExportProfile ?: return@registerForActivityResult
        pendingExportProfile = null
        if (uri != null) {
            lifecycleScope.launch {
                val raw = repo.loadRawConfig(profile)
                app.container.storageManager.writeTextToUri(uri, raw)
                    .onSuccess {
                        Toast.makeText(this@MainActivity, R.string.msg_conf_exported, Toast.LENGTH_SHORT).show()
                    }
                    .onFailure { err ->
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.msg_operation_failed, err.message ?: "unknown"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        SystemBarInsetsHelper.applyBlackSystemBarInsets(
            activity = this,
            rootView = binding.drawerLayout,
            includeImeBottom = true,
            paintRootBlack = true
        )

        sortOrder = prefs.sortOrder

        if (!prefs.firstRunCompleted) {
            startActivity(Intent(this, SetupWizardActivity::class.java))
        }

        setupToolbarAndDrawer()
        setupTabsSearchSort()
        setupRecyclerViews()
        setupNativeStatusBanner()
        observeData()
        setupBackHandling()

        binding.fabNewProfile.setOnClickListener {
            startActivity(Intent(this, ProfileEditorActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        setupNativeStatusBanner()
    }

    private fun setupToolbarAndDrawer() {
        binding.toolbar.setNavigationOnClickListener {
            binding.drawerLayout.openDrawer(GravityCompat.START)
        }
        binding.toolbar.inflateMenu(R.menu.main_toolbar_menu)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_import_mgc -> {
                    importMgcLauncher.launch(
                        arrayOf(
                            MgcFilenameUtil.MGC_MIME_TYPE,
                            "application/zip",
                            "application/octet-stream",
                            "*/*"
                        )
                    )
                    true
                }
                R.id.action_export_all_mgc -> {
                    if (allProfilesCache.isEmpty()) {
                        Toast.makeText(this, "No profiles available to export.", Toast.LENGTH_SHORT).show()
                    } else {
                        exportAllMgcTreeLauncher.launch(null)
                    }
                    true
                }
                R.id.action_import_conf -> {
                    importConfLauncher.launch(arrayOf("text/*", "application/octet-stream", "*/*"))
                    true
                }
                R.id.action_wizard -> {
                    startActivity(Intent(this, SetupWizardActivity::class.java))
                    true
                }
                R.id.action_diagnostics -> {
                    startActivity(Intent(this, DiagnosticsActivity::class.java))
                    true
                }
                else -> false
            }
        }

        binding.navigationView.setNavigationItemSelectedListener { item ->
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            when (item.itemId) {
                R.id.nav_profiles -> binding.mainTabs.getTabAt(0)?.select()
                R.id.nav_favourites -> binding.mainTabs.getTabAt(1)?.select()
                R.id.nav_recent -> binding.mainTabs.getTabAt(2)?.select()
                R.id.nav_drives -> startActivity(Intent(this, DriveManagerActivity::class.java))
                R.id.nav_settings -> startActivity(Intent(this, SettingsActivity::class.java))
                R.id.nav_diagnostics -> startActivity(Intent(this, DiagnosticsActivity::class.java))
                R.id.nav_about -> startActivity(Intent(this, AboutActivity::class.java))
            }
            true
        }
    }

    private fun setupNativeStatusBanner() {
        val available = NativeBridge.isNativeAvailable
        val hostReady = NativeBridge.isSdlHostReady
        val fullyReady = available && hostReady
        binding.bannerNativeStatus.visibility = if (fullyReady) View.GONE else View.VISIBLE
        binding.btnBannerDiagnostics.setOnClickListener {
            startActivity(Intent(this, DiagnosticsActivity::class.java))
        }
        val header = binding.navigationView.getHeaderView(0)
        val badge = header.findViewById<android.widget.TextView>(R.id.nav_core_badge)
        when {
            fullyReady -> {
                badge.text = "NATIVE CORE READY"
                badge.setTextColor(getColor(R.color.dos_green))
            }
            available -> {
                binding.tvBannerNativeTitle.text = "SDL2 Host Bridge Not Ready"
                binding.tvBannerNativeTitle.setTextColor(getColor(R.color.dos_amber))
                binding.tvBannerNativeBody.text = "Native .so libraries loaded, awaiting SDL host"
                badge.text = "CORE LOADED • NO SDL HOST"
                badge.setTextColor(getColor(R.color.dos_amber))
            }
            else -> {
                binding.tvBannerNativeTitle.setText(R.string.native_missing_title)
                binding.tvBannerNativeTitle.setTextColor(getColor(R.color.dos_red))
                binding.tvBannerNativeBody.setText(R.string.status_native_missing_short)
                badge.text = getString(R.string.status_native_missing_short)
                badge.setTextColor(getColor(R.color.dos_red))
            }
        }
    }

    private fun setupTabsSearchSort() {
        binding.mainTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                currentTab = tab.position
                binding.searchSortBar.visibility = if (currentTab == 2) View.GONE else View.VISIBLE
                renderList()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        binding.etSearch.doAfterTextChanged { text ->
            searchQuery = text?.toString()?.trim().orEmpty()
            renderList()
        }

        val sortAdapter = ArrayAdapter.createFromResource(
            this, R.array.sort_entries, android.R.layout.simple_spinner_dropdown_item
        )
        binding.spinnerSort.adapter = sortAdapter
        val values = resources.getStringArray(R.array.sort_values)
        val idx = values.indexOf(sortOrder).coerceAtLeast(0)
        binding.spinnerSort.setSelection(idx)
        binding.spinnerSort.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                sortOrder = values[position]
                prefs.sortOrder = sortOrder
                renderList()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun setupRecyclerViews() {
        profileAdapter = ProfileAdapter(
            onStart = { launchProfile(it) },
            onConfigure = { openConfig(it) },
            onDrives = { openDrives(it) },
            onToggleFavourite = { p ->
                lifecycleScope.launch { repo.setFavourite(p.id, !p.isFavourite) }
            },
            onMenuAction = { p, actionId -> handleProfileMenu(p, actionId) }
        )

        recentAdapter = RecentAdapter { entry ->
            when (entry.entryType) {
                "profile", "config" -> {
                    val id = entry.targetId.toLongOrNull() ?: return@RecentAdapter
                    lifecycleScope.launch {
                        repo.getProfile(id)?.let { launchProfile(it) }
                    }
                }
                "drive" -> startActivity(Intent(this, DriveManagerActivity::class.java))
            }
        }

        binding.rvProfiles.layoutManager = LinearLayoutManager(this)
        binding.rvProfiles.adapter = profileAdapter
    }

    private fun observeData() {
        lifecycleScope.launch {
            combine(
                repo.allProfiles,
                repo.observeRecent(prefs.recentListLimit)
            ) { profiles, recent ->
                profiles to recent
            }.collect { (profiles, recent) ->
                allProfilesCache = profiles
                recentCache = recent
                renderList()
            }
        }
    }

    private fun renderList() {
        if (currentTab == 2) {
            if (binding.rvProfiles.adapter !== recentAdapter) {
                binding.rvProfiles.adapter = recentAdapter
            }
            recentAdapter.submitList(recentCache)
            val empty = recentCache.isEmpty()
            binding.emptyStateContainer.visibility = if (empty) View.VISIBLE else View.GONE
            if (empty) {
                binding.tvEmptyTitle.setText(R.string.empty_recent_title)
                binding.tvEmptyMsg.setText(R.string.empty_recent_msg)
            }
            return
        }

        if (binding.rvProfiles.adapter !== profileAdapter) {
            binding.rvProfiles.adapter = profileAdapter
        }

        var list = if (currentTab == 1) {
            allProfilesCache.filter { it.isFavourite }
        } else {
            allProfilesCache
        }

        if (searchQuery.isNotBlank()) {
            val q = searchQuery.lowercase()
            list = list.filter {
                it.name.lowercase().contains(q) ||
                    it.groupName.lowercase().contains(q) ||
                    it.machine.lowercase().contains(q)
            }
        }

        list = when (sortOrder) {
            "last_used" -> list.sortedByDescending { it.lastRunAt }
            "created" -> list.sortedByDescending { it.createdAt }
            else -> list.sortedBy { it.name.lowercase() }
        }

        profileAdapter.submitList(list)
        val empty = list.isEmpty()
        binding.emptyStateContainer.visibility = if (empty) View.VISIBLE else View.GONE
        if (empty) {
            if (currentTab == 1) {
                binding.tvEmptyTitle.setText(R.string.empty_favourites_title)
                binding.tvEmptyMsg.setText(R.string.empty_favourites_msg)
            } else {
                binding.tvEmptyTitle.setText(R.string.empty_profiles_title)
                binding.tvEmptyMsg.setText(R.string.empty_profiles_msg)
            }
        }
    }

    private fun launchProfile(profile: DosProfileEntity) {
        prefs.lastProfileId = profile.id
        lifecycleScope.launch {
            repo.recordRecent("profile", profile.name, "${profile.machine} • ${profile.memoryMb} MB", profile.id.toString())
        }
        startActivity(
            Intent(this, EmulatorActivity::class.java)
                .putExtra(EmulatorActivity.EXTRA_PROFILE_ID, profile.id)
        )
    }

    private fun openConfig(profile: DosProfileEntity) {
        startActivity(
            Intent(this, ConfigEditorActivity::class.java)
                .putExtra(ConfigEditorActivity.EXTRA_PROFILE_ID, profile.id)
        )
    }

    private fun openDrives(profile: DosProfileEntity) {
        startActivity(
            Intent(this, DriveManagerActivity::class.java)
                .putExtra(DriveManagerActivity.EXTRA_PROFILE_ID, profile.id)
        )
    }

    private fun handleProfileMenu(profile: DosProfileEntity, itemId: Int) {
        when (itemId) {
            R.id.pm_edit -> startActivity(
                Intent(this, ProfileEditorActivity::class.java)
                    .putExtra(ProfileEditorActivity.EXTRA_PROFILE_ID, profile.id)
            )
            R.id.pm_configure -> openConfig(profile)
            R.id.pm_drives -> openDrives(profile)
            R.id.pm_validate -> startActivity(
                Intent(this, ProfileValidationActivity::class.java)
                    .putExtra(ProfileValidationActivity.EXTRA_PROFILE_ID, profile.id)
            )
            R.id.pm_duplicate -> {
                AlertDialog.Builder(this)
                    .setTitle(R.string.dialog_duplicate_profile_title)
                    .setMessage(getString(R.string.dialog_duplicate_profile_msg, profile.name))
                    .setPositiveButton(R.string.action_duplicate) { _, _ ->
                        lifecycleScope.launch {
                            repo.duplicateProfile(profile, "${profile.name} (Copy)")
                            Toast.makeText(this@MainActivity, R.string.msg_profile_duplicated, Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton(R.string.action_cancel, null)
                    .show()
            }
            R.id.pm_rename -> {
                val input = EditText(this).apply { setText(profile.name) }
                AlertDialog.Builder(this)
                    .setTitle(R.string.dialog_rename_profile_title)
                    .setView(input)
                    .setPositiveButton(R.string.action_save) { _, _ ->
                        val newName = input.text.toString().trim()
                        if (newName.isNotEmpty()) {
                            lifecycleScope.launch { repo.renameProfile(profile, newName) }
                        }
                    }
                    .setNegativeButton(R.string.action_cancel, null)
                    .show()
            }
            R.id.pm_export_mgc -> {
                MgcUiHelper.showExportDialog(
                    activity = this,
                    profile = profile,
                    repo = repo,
                    mgcRepo = app.container.mgcRepository,
                    prefs = prefs
                ) { defaultFilename, selectedAssets ->
                    pendingMgcExportProfile = profile
                    pendingMgcExportAssets = selectedAssets
                    exportMgcLauncher.launch(defaultFilename)
                }
            }
            R.id.pm_export -> {
                pendingExportProfile = profile
                val safe = app.container.storageManager.sanitizeFileName(profile.name)
                exportConfLauncher.launch("${safe}.conf")
            }
            R.id.pm_delete -> {
                AlertDialog.Builder(this)
                    .setTitle(R.string.dialog_delete_profile_title)
                    .setMessage(getString(R.string.dialog_delete_profile_msg, profile.name))
                    .setPositiveButton(R.string.action_delete) { _, _ ->
                        lifecycleScope.launch {
                            repo.deleteProfile(profile)
                            Toast.makeText(this@MainActivity, R.string.msg_profile_deleted, Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton(R.string.action_cancel, null)
                    .show()
            }
        }
    }

    private fun setupBackHandling() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                } else if (prefs.confirmBeforeExit) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle(R.string.dialog_exit_confirm_title)
                        .setMessage(R.string.dialog_exit_confirm_msg)
                        .setPositiveButton(R.string.action_ok) { _, _ -> finish() }
                        .setNegativeButton(R.string.action_cancel, null)
                        .show()
                } else {
                    finish()
                }
            }
        })
    }
}
