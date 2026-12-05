package tv.projectivy.plugin.wallpaperprovider.overflight

import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.View
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.drawable.toDrawable
import androidx.leanback.app.GuidedStepSupportFragment
import androidx.leanback.widget.GuidanceStylist.Guidance
import androidx.leanback.widget.GuidedAction
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.projectivy.plugin.wallpaperprovider.overflight.WallpaperProviderService.Companion.MAX_WALLPAPERS_COUNT

class SettingsFragment : GuidedStepSupportFragment() {
    private var predefinedSources: List<MediaSource> = emptyList()
    private val sourceDrawables = mutableMapOf<String, Drawable>()
    private var defaultGuidanceIcon: Drawable? = null
    private var defaultGuidanceDescription: String = ""
    private var focusedSubActionId: Long? = null
    private var wallpaperCountJob: Job? = null

    override fun onCreateGuidance(savedInstanceState: Bundle?): Guidance {
        defaultGuidanceDescription = "v${BuildConfig.VERSION_NAME}\n\n${getString(R.string.plugin_description)}"
        defaultGuidanceIcon = AppCompatResources.getDrawable(requireActivity(), R.mipmap.ic_banner)
        return Guidance(
            getString(R.string.plugin_short_name),
            defaultGuidanceDescription,
            getString(R.string.settings),
            defaultGuidanceIcon
        )
    }

    override fun onCreateActions(actions: MutableList<GuidedAction>, savedInstanceState: Bundle?) {
        PreferencesManager.init(requireContext())
        NetClientManager.init(requireContext())

        GuidedAction.Builder(context)
            .id(ACTION_ID_VIDEO_4K)
            .title(getString(R.string.setting_video_4k))
            .checkSetId(GuidedAction.CHECKBOX_CHECK_SET_ID)
            .checked(PreferencesManager.video_4k)
            .build()
            .also { actions.add(it) }

        GuidedAction.Builder(context)
            .id(ACTION_ID_VIDEO_HDR)
            .title(getString(R.string.setting_video_hdr))
            .checkSetId(GuidedAction.CHECKBOX_CHECK_SET_ID)
            .checked(PreferencesManager.video_hdr)
            .build()
            .also { actions.add(it) }

        GuidedAction.Builder(context)
            .id(ACTION_ID_FALLBACK)
            .title(getString(R.string.setting_fallback))
            .checkSetId(GuidedAction.CHECKBOX_CHECK_SET_ID)
            .checked(PreferencesManager.fallback)
            .build()
            .also { actions.add(it) }

        GuidedAction.Builder(context)
            .id(ACTION_ID_PREDEFINED_SOURCES)
            .title(getString(R.string.setting_predefined_sources))
            .description(getString(R.string.loading))
            .enabled(false)
            .build()
            .also { actions.add(it) }

        val currentVideoSourceUrl = PreferencesManager.mediaSourceUrl
        GuidedAction.Builder(context)
            .id(ACTION_ID_MEDIA_SOURCE_URL)
            .title(getString(R.string.setting_media_source))
            .description(currentVideoSourceUrl)
            .editDescription(currentVideoSourceUrl)
            .descriptionEditable(true)
            .build()
            .also { actions.add(it) }

        GuidedAction.Builder(context)
            .id(ACTION_ID_CACHE_DURATION)
            .title(getString(R.string.setting_cache_duration))
            .description(PreferencesManager.cacheDurationHours.toString())
            .editDescription(PreferencesManager.cacheDurationHours.toString())
            .descriptionEditable(true)
            .build()
            .also { actions.add(it) }

        val currentFilterKeywords = PreferencesManager.filterKeywords
        GuidedAction.Builder(context)
            .id(ACTION_ID_FILTER_KEYWORDS)
            .title(getString(R.string.setting_filter_keywords))
            .description(currentFilterKeywords)
            .editDescription(currentFilterKeywords)
            .descriptionEditable(true)
            .build()
            .also { actions.add(it) }

        GuidedAction.Builder(context)
            .id(ACTION_ID_WALLPAPER_COUNT)
            .title(getString(R.string.setting_wallpaper_count))
            .description(getString(R.string.loading))
            .infoOnly(true)
            .build()
            .also { actions.add(it) }

        GuidedAction.Builder(context)
            .id(ACTION_ID_ABOUT)
            .title(getString(R.string.setting_about_terms))
            .hasNext(true)
            .build()
            .also { actions.add(it) }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        loadPredefinedSources()
        updateWallpaperCount()
    }

    override fun onDestroyView() {
        focusedSubActionId = null
        super.onDestroyView()
    }

    override fun onGuidedActionClicked(action: GuidedAction) {
        when (action.id) {
            ACTION_ID_VIDEO_4K -> {
                PreferencesManager.video_4k = action.isChecked
                updateWallpaperCount()
            }
            ACTION_ID_VIDEO_HDR -> {
                PreferencesManager.video_hdr = action.isChecked
                updateWallpaperCount()
            }
            ACTION_ID_FALLBACK -> {
                PreferencesManager.fallback = action.isChecked
                updateWallpaperCount()
            }
            ACTION_ID_MEDIA_SOURCE_URL -> {
                val params: CharSequence? = action.editDescription
                PreferencesManager.mediaSourceUrl = (params ?: PreferencesManager.DEFAULT_MEDIA_SOURCE_URL).toString()
                findActionById(ACTION_ID_MEDIA_SOURCE_URL)?.apply {
                    description = PreferencesManager.mediaSourceUrl
                    editDescription = PreferencesManager.mediaSourceUrl
                }
                notifyActionChangedIfFound(ACTION_ID_MEDIA_SOURCE_URL)
                syncPredefinedSourceSelection()
                updateWallpaperCount()
            }
            ACTION_ID_CACHE_DURATION -> {
                val params: CharSequence? = action.editDescription
                PreferencesManager.cacheDurationHours = (params?.toString()?.toIntOrNull() ?: PreferencesManager.DEFAULT_CACHE_DURATION_HOURS).coerceAtLeast(0)
                findActionById(ACTION_ID_CACHE_DURATION)?.description = PreferencesManager.cacheDurationHours.toString()
                notifyActionChangedIfFound(ACTION_ID_CACHE_DURATION)
            }
            ACTION_ID_FILTER_KEYWORDS -> {
                val params: CharSequence? = action.editDescription
                PreferencesManager.filterKeywords = params?.toString() ?: ""
                findActionById(ACTION_ID_FILTER_KEYWORDS)?.description = PreferencesManager.filterKeywords
                notifyActionChangedIfFound(ACTION_ID_FILTER_KEYWORDS)
                updateWallpaperCount()
            }
            ACTION_ID_ABOUT -> {
                add(parentFragmentManager, AboutFragment())
            }
        }
    }

    override fun onSubGuidedActionClicked(action: GuidedAction): Boolean {
        if (action.id >= ACTION_ID_PREDEFINED_SOURCE_BASE) {
            val index = (action.id - ACTION_ID_PREDEFINED_SOURCE_BASE).toInt()
            val selectedSource = predefinedSources.getOrNull(index) ?: return true
            PreferencesManager.mediaSourceUrl = selectedSource.sourceUrl
            findActionById(ACTION_ID_MEDIA_SOURCE_URL)?.apply {
                description = PreferencesManager.mediaSourceUrl
                editDescription = PreferencesManager.mediaSourceUrl
            }
            notifyActionChangedIfFound(ACTION_ID_MEDIA_SOURCE_URL)
            syncPredefinedSourceSelection()
            updateWallpaperCount()
        }
        return true
    }

    override fun onGuidedActionFocused(action: GuidedAction) {
        if (action.id >= ACTION_ID_PREDEFINED_SOURCE_BASE) {
            focusedSubActionId = action.id
            val index = (action.id - ACTION_ID_PREDEFINED_SOURCE_BASE).toInt()
            val source = predefinedSources.getOrNull(index)
            if (source != null) {
                guidanceStylist.titleView?.text = source.title
                guidanceStylist.descriptionView?.text = source.description.ifBlank { source.sourceUrl }
                guidanceStylist.iconView?.setImageDrawable(
                    sourceDrawables[source.image.trim()] ?: defaultGuidanceIcon
                )
            }
        } else if (focusedSubActionId != null) {
            focusedSubActionId = null
            guidanceStylist.titleView?.text = getString(R.string.plugin_short_name)
            guidanceStylist.descriptionView?.text = defaultGuidanceDescription
            guidanceStylist.iconView?.setImageDrawable(defaultGuidanceIcon)
        }
    }

    private fun loadPredefinedSources() {
        viewLifecycleOwner.lifecycleScope.launch {
            val sources = WallpaperProviderService.fetchPredefinedSources()
            predefinedSources = sources
            val presetAction = findActionById(ACTION_ID_PREDEFINED_SOURCES) ?: return@launch

            if (sources.isEmpty()) {
                presetAction.subActions = null
                presetAction.isEnabled = false
                presetAction.description = getString(R.string.setting_predefined_sources_unavailable)
                notifyActionChangedIfFound(ACTION_ID_PREDEFINED_SOURCES)
                return@launch
            }

            val currentUrl = PreferencesManager.mediaSourceUrl.trim()
            presetAction.subActions = sources.mapIndexed { index, source ->
                GuidedAction.Builder(context)
                    .id(ACTION_ID_PREDEFINED_SOURCE_BASE + index)
                    .title(source.title)
                    .description(source.description)
                    .multilineDescription(true)
                    .checkSetId(CHECK_SET_ID_MEDIA_SOURCE)
                    .checked(source.sourceUrl.trim() == currentUrl)
                    .build()
            }
            presetAction.isEnabled = true
            presetAction.description = sources.firstOrNull { it.sourceUrl.trim() == currentUrl }?.title
                ?: getString(R.string.setting_predefined_sources_custom)
            notifyActionChangedIfFound(ACTION_ID_PREDEFINED_SOURCES)

            preloadSourceImages(sources)
        }
    }

    private fun preloadSourceImages(sources: List<MediaSource>) {
        sources.map { it.image.trim() }
            .filter { it.isNotBlank() && !sourceDrawables.containsKey(it) }
            .distinct()
            .forEach { imageUrl ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val bitmap = withContext(Dispatchers.IO) {
                        NetClientManager.requestBitmap(imageUrl)
                    } ?: return@launch
                    if (!isAdded) return@launch
                    val drawable = bitmap.toDrawable(resources)
                    sourceDrawables[imageUrl] = drawable

                    val focusedIndex = focusedSubActionId?.minus(ACTION_ID_PREDEFINED_SOURCE_BASE)?.toInt()
                    if (focusedIndex != null && predefinedSources.getOrNull(focusedIndex)?.image?.trim() == imageUrl) {
                        guidanceStylist.iconView?.setImageDrawable(drawable)
                    }
                }
            }
    }

    private fun syncPredefinedSourceSelection() {
        if (predefinedSources.isEmpty()) return
        val presetAction = findActionById(ACTION_ID_PREDEFINED_SOURCES) ?: return
        val currentUrl = PreferencesManager.mediaSourceUrl.trim()
        presetAction.subActions?.forEachIndexed { index, subAction ->
            val source = predefinedSources.getOrNull(index)
            subAction.isChecked = source?.sourceUrl?.trim() == currentUrl
        }
        presetAction.description = predefinedSources.firstOrNull { it.sourceUrl.trim() == currentUrl }?.title
            ?: getString(R.string.setting_predefined_sources_custom)
        notifyActionChangedIfFound(ACTION_ID_PREDEFINED_SOURCES)
    }

    private fun notifyActionChangedIfFound(actionId: Long) {
        val position = findActionPositionById(actionId)
        if (position >= 0) {
            notifyActionChanged(position)
        }
    }

    private fun updateWallpaperCount() {
        wallpaperCountJob?.cancel()
        wallpaperCountJob = viewLifecycleOwner.lifecycleScope.launch {
            val countAction = findActionById(ACTION_ID_WALLPAPER_COUNT) ?: return@launch
            countAction.description = getString(R.string.loading)
            notifyActionChangedIfFound(ACTION_ID_WALLPAPER_COUNT)

            val wallpapers = WallpaperProviderService.fetchWallpapers()
            countAction.description = if (wallpapers.size == MAX_WALLPAPERS_COUNT) {
                "${wallpapers.size}+"
            } else {
                wallpapers.size.toString()
            }
            notifyActionChangedIfFound(ACTION_ID_WALLPAPER_COUNT)
        }
    }

    companion object {
        private const val ACTION_ID_VIDEO_4K = 1L
        private const val ACTION_ID_VIDEO_HDR = 2L
        private const val ACTION_ID_FALLBACK = 3L
        private const val ACTION_ID_MEDIA_SOURCE_URL = 4L
        private const val ACTION_ID_CACHE_DURATION = 5L
        private const val ACTION_ID_FILTER_KEYWORDS = 6L
        private const val ACTION_ID_WALLPAPER_COUNT = 7L
        private const val ACTION_ID_PREDEFINED_SOURCES = 8L
        private const val ACTION_ID_ABOUT = 9L
        private const val ACTION_ID_PREDEFINED_SOURCE_BASE = 1000L
        private const val CHECK_SET_ID_MEDIA_SOURCE = 100
    }
}
