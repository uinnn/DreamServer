package com.dreamserver;

import org.junit.platform.suite.api.ConfigurationParameter;
import org.junit.platform.suite.api.IncludeTags;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/** The suites of Paper only look at the packages of Paper. */
@Suite
@IncludeTags("AllFeatures")
@SelectPackages("com.dreamserver")
@ConfigurationParameter(key = "TestSuite", value = "AllFeatures")
public class DreamAllFeaturesTestSuite {
}
