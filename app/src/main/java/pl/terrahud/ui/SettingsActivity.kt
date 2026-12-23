package pl.terrahud.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import pl.terrahud.R
import pl.terrahud.data.MapRepository
import pl.terrahud.data.TerrainRepository
import java.util.Locale

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.settingsContainer, SettingsFragment())
                .commit()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    class SettingsFragment : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.preferences, rootKey)
            val repo = TerrainRepository(requireContext())
            val mapRepo = MapRepository(requireContext())
            findPreference<Preference>("clear_cache")?.apply {
                summary = String.format(Locale.US, "%.1f MB kafli terenu i mapy w pamięci", (repo.cacheSizeBytes() + mapRepo.cacheSizeBytes()) / 1_048_576.0)
                setOnPreferenceClickListener {
                    repo.clearCache()
                    mapRepo.clearCache()
                    summary = "0.0 MB"
                    Toast.makeText(requireContext(), R.string.cache_cleared, Toast.LENGTH_SHORT).show()
                    true
                }
            }
        }
    }
}
