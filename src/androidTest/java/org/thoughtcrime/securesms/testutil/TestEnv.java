package org.thoughtcrime.securesms.testutil;

import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.rules.ExternalResource;
import org.junit.rules.RuleChain;
import org.junit.rules.TestRule;
import org.thoughtcrime.securesms.util.Prefs;

public final class TestEnv {
  private TestEnv() {}

  public static TestRule forScreenshots() {
    return RuleChain.outerRule(new DisableAnimations())
        .around(
            new ExternalResource() {
              @Override
              protected void before() {
                Ime.disableStylusHandwriting();
              }
            })
        .around(
            new ExternalResource() {
              @Override
              protected void before() {
                Prefs.setScreenSecurityEnabled(
                    InstrumentationRegistry.getInstrumentation().getTargetContext(), false);
              }
            })
        .around(SystemUiDemoMode.clean());
  }
}
