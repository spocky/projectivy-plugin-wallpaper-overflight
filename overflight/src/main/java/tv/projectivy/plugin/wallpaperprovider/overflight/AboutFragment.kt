package tv.projectivy.plugin.wallpaperprovider.overflight

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.net.toUri
import androidx.leanback.app.GuidedStepSupportFragment
import androidx.leanback.widget.GuidanceStylist.Guidance
import androidx.leanback.widget.GuidedAction

class AboutFragment : GuidedStepSupportFragment() {

    override fun onCreateGuidance(savedInstanceState: Bundle?): Guidance {
        return Guidance(
            getString(R.string.setting_about_terms),
            getString(R.string.about_disclaimer),
            getString(R.string.plugin_short_name),
            AppCompatResources.getDrawable(requireActivity(), R.mipmap.ic_banner)
        )
    }

    override fun onCreateActions(actions: MutableList<GuidedAction>, savedInstanceState: Bundle?) {
        GuidedAction.Builder(context)
            .id(ACTION_ID_TERMS)
            .title(getString(R.string.terms_of_service))
            .description(getString(R.string.terms_of_service_url))
            .build()
            .also { actions.add(it) }

        GuidedAction.Builder(context)
            .id(ACTION_ID_BACK)
            .title(getString(R.string.back))
            .build()
            .also { actions.add(it) }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        guidanceStylist.descriptionView?.apply {
            maxLines = Int.MAX_VALUE
            ellipsize = null
        }
    }

    override fun onGuidedActionClicked(action: GuidedAction) {
        when (action.id) {
            ACTION_ID_TERMS -> {
                val intent = Intent(Intent.ACTION_VIEW, getString(R.string.terms_of_service_url).toUri())
                try {
                    startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(requireContext(), R.string.no_browser_found, Toast.LENGTH_SHORT).show()
                }
            }
            ACTION_ID_BACK -> {
                parentFragmentManager.popBackStack()
            }
        }
    }

    companion object {
        private const val ACTION_ID_TERMS = 1L
        private const val ACTION_ID_BACK = 2L
    }
}
