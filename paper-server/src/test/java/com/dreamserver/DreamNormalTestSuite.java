package com.dreamserver;

import org.junit.platform.suite.api.ConfigurationParameter;
import org.junit.platform.suite.api.IncludeTags;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/** The suites of Paper only look at the packages of Paper. */
@Suite
@IncludeTags("Normal")
@SelectPackages("com.dreamserver")
@ConfigurationParameter(key = "TestSuite", value = "Normal")
public class DreamNormalTestSuite {
}
