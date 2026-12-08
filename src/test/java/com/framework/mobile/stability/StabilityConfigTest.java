package com.framework.mobile.stability;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class StabilityConfigTest {

    @Test
    void sampleFilesLoad() throws Exception {
        StabilityConfig c = StabilityConfig.fromProperties(Path.of("src/main/resources/mobile-stability.properties"));
        assertEquals(700L, c.quietPeriodMs);
        assertEquals(5, c.loaderXpaths.size());
        assertNull(c.useFullPageSource, "auto");
        assertEquals(2, c.webLoaderCss.size());
        assertTrue(new PageSourceAnalyzer(c).invalidXpaths().isEmpty(), "sample loader XPaths are valid XPath 1.0");
    }
}
