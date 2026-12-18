package org.thoughtcrime.securesms.preferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import androidx.preference.Preference;
import androidx.preference.PreferenceManager;
import androidx.preference.PreferenceScreen;
import androidx.preference.TwoStatePreference;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.util.Prefs;

/**
 * Test that on a new installation, the "Screen Security" toggle in "Settings / Advanced" shows the
 * state that is actually enforced.
 */
@RunWith(AndroidJUnit4.class)
@SmallTest
public class ScreenSecurityPreferenceTest {

  private Context context;

  @Before
  public void removeStoredScreenSecurityValue() {
    context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    // simulate a new installation where the user has not changed the setting yet
    PreferenceManager.getDefaultSharedPreferences(context)
        .edit()
        .remove(Prefs.SCREEN_SECURITY_PREF)
        .commit();
  }

  @Test
  public void freshInstall_screenSecurityIsEnabledByDefault() {
    assertTrue(Prefs.isScreenSecurityEnabled(context));
  }

  @Test
  public void freshInstall_toggleShowsTheEnforcedState() {
    boolean enforced = Prefs.isScreenSecurityEnabled(context);
    assertEquals(enforced, inflateScreenSecurityPreference().isChecked());
  }

  private TwoStatePreference inflateScreenSecurityPreference() {
    PreferenceManager preferenceManager = new PreferenceManager(context);
    PreferenceScreen screen =
        preferenceManager.inflateFromResource(context, R.xml.preferences_advanced, null);
    Preference preference = screen.findPreference(Prefs.SCREEN_SECURITY_PREF);
    assertNotNull(preference);
    return (TwoStatePreference) preference;
  }
}
