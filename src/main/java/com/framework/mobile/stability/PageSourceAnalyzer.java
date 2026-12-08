package com.framework.mobile.stability;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpression;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Works on one Appium page-source snapshot (Android UiAutomator2 or iOS XCUITest XML), locally:
 *
 * <ul>
 *   <li>Evaluates ALL the team's loader XPaths against the snapshot in one pass, so 25 loaders
 *       cost one Appium call instead of 25 (Appium evaluates XPath on this same XML, so the
 *       existing XPaths work unchanged).</li>
 *   <li>Finds loaders generically: spinner classes, loader-like ids, "Loading..." text.</li>
 *   <li>Builds a structural fingerprint so two snapshots can be compared for "nothing changed".</li>
 * </ul>
 *
 * <p>No Appium dependency, so it is unit-testable offline. Not thread-safe: one per driver.
 */
public final class PageSourceAnalyzer {

    private static final Logger LOG = Logger.getLogger(PageSourceAnalyzer.class.getName());
    private static final Pattern ANDROID_BOUNDS = Pattern.compile("\\[(-?\\d+),(-?\\d+)]\\[(-?\\d+),(-?\\d+)]");

    private final StabilityConfig config;
    private final XPath xpath = XPathFactory.newInstance().newXPath();
    private final Map<String, XPathExpression> compiled = new LinkedHashMap<>();
    private final Set<String> badXpaths = new HashSet<>();
    private final DocumentBuilder builder;

    public PageSourceAnalyzer(StabilityConfig config) {
        this.config = config;
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setExpandEntityReferences(false);
            f.setNamespaceAware(false);
            builder = f.newDocumentBuilder();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot create XML parser", e);
        }
        for (String xp : config.loaderXpaths) compile(xp);
    }

    /** Result of analysing one snapshot. */
    public static final class Analysis {
        public final String fingerprint;
        public final List<String> visibleLoaders;
        public final int nodeCount;

        Analysis(String fingerprint, List<String> visibleLoaders, int nodeCount) {
            this.fingerprint = fingerprint;
            this.visibleLoaders = visibleLoaders;
            this.nodeCount = nodeCount;
        }

        public boolean loaderVisible() {
            return !visibleLoaders.isEmpty();
        }
    }

    public Analysis analyze(String pageSource) {
        Document doc;
        try {
            doc = builder.parse(new InputSource(new StringReader(sanitize(pageSource))));
        } catch (Exception e) {
            // A source we cannot parse is treated as "changing": the waiter will sample again.
            LOG.fine("Unparseable page source: " + e.getMessage());
            return new Analysis("unparseable:" + pageSource.length() + ":" + pageSource.hashCode(),
                    List.of(), 0);
        }

        List<String> loaders = new ArrayList<>();
        Set<Node> seen = new HashSet<>();

        // 1) The team's own loader XPaths, all against this one snapshot.
        for (Map.Entry<String, XPathExpression> e : compiled.entrySet()) {
            try {
                NodeList hits = (NodeList) e.getValue().evaluate(doc, XPathConstants.NODESET);
                for (int i = 0; i < hits.getLength(); i++) {
                    Node n = hits.item(i);
                    if (n instanceof Element && isVisible((Element) n) && !isIgnoredLoader((Element) n) && seen.add(n)) {
                        loaders.add("xpath " + e.getKey() + " -> " + describe((Element) n));
                    }
                }
            } catch (XPathExpressionException ex) {
                // Some XPath 2.0-only expressions compile but fail on evaluation; report once.
                if (badXpaths.add(e.getKey())) LOG.warning("Loader XPath failed locally, skipped: " + e.getKey());
            }
        }

        // 2) Generic heuristics + fingerprint in one tree walk.
        StringBuilder fp = new StringBuilder(8192);
        int[] count = {0};
        Element root = doc.getDocumentElement();
        walk(root, fp, count, loaders, seen);

        return new Analysis(sha256(fp.toString()), List.copyOf(loaders), count[0]);
    }

    private void walk(Element e, StringBuilder fp, int[] count, List<String> loaders, Set<Node> seen) {
        count[0]++;
        String id = idOf(e);
        boolean visible = isVisible(e);

        if (config.ignoreChangeIdPattern != null && !id.isEmpty() && config.ignoreChangeIdPattern.matcher(id).matches()) {
            return; // whole subtree excluded from change detection (and from heuristics)
        }

        if (visible) {
            if (config.useGenericLoaderHeuristics && !seen.contains(e) && looksLikeLoader(e, id) && !isIgnoredLoader(e)) {
                seen.add(e);
                loaders.add("heuristic -> " + describe(e));
            }
            // Fingerprint only what a user could see. Deliberately excludes 'focused'
            // (caret/focus moves are not page changes) and iOS 'value' of indicators.
            fp.append(e.getTagName()).append('|')
              .append(id).append('|')
              .append(attr(e, "text")).append('|')
              .append(attr(e, "content-desc")).append('|')
              .append(attr(e, "label")).append('|')
              .append(boundsKey(e)).append('|')
              .append(attr(e, "checked")).append(attr(e, "selected")).append(attr(e, "enabled"))
              .append('\n');
        }

        for (Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c instanceof Element) walk((Element) c, fp, count, loaders, seen);
        }
    }

    private boolean looksLikeLoader(Element e, String id) {
        String cls = e.getTagName();
        String clsAttr = attr(e, "class");
        String type = attr(e, "type");
        if (matches(config.loaderClassPattern, cls) || matches(config.loaderClassPattern, clsAttr)
                || matches(config.loaderClassPattern, type)) {
            return true;
        }
        if (!id.isEmpty() && matches(config.loaderIdPattern, id)) return true;
        return matches(config.loaderTextPattern, attr(e, "text"))
                || matches(config.loaderTextPattern, attr(e, "content-desc"))
                || matches(config.loaderTextPattern, attr(e, "label"));
    }

    private boolean isIgnoredLoader(Element e) {
        if (config.ignoreLoaderIdPattern == null) return false;
        String id = idOf(e);
        return !id.isEmpty() && config.ignoreLoaderIdPattern.matcher(id).matches();
    }

    /** Android: resource-id. iOS: name (accessibility id). */
    static String idOf(Element e) {
        String rid = attr(e, "resource-id");
        return rid.isEmpty() ? attr(e, "name") : rid;
    }

    /**
     * Visible = the driver says so (Android 'displayed', iOS 'visible') AND it has an area.
     * If the attribute was excluded from the source (iOS pageSourceExcludedAttributes) only area counts.
     */
    static boolean isVisible(Element e) {
        String displayed = attr(e, "displayed");
        if (!displayed.isEmpty() && !"true".equals(displayed)) return false;
        String visible = attr(e, "visible");
        if (!visible.isEmpty() && !"true".equals(visible)) return false;
        return hasArea(e);
    }

    static boolean hasArea(Element e) {
        String b = attr(e, "bounds");
        if (!b.isEmpty()) {
            Matcher m = ANDROID_BOUNDS.matcher(b);
            if (m.matches()) {
                int w = Integer.parseInt(m.group(3)) - Integer.parseInt(m.group(1));
                int h = Integer.parseInt(m.group(4)) - Integer.parseInt(m.group(2));
                return w > 0 && h > 0;
            }
        }
        String w = attr(e, "width"), h = attr(e, "height");
        if (!w.isEmpty() && !h.isEmpty()) {
            try {
                return Double.parseDouble(w) > 0 && Double.parseDouble(h) > 0;
            } catch (NumberFormatException ignored) {
                return true;
            }
        }
        return true;
    }

    private static String boundsKey(Element e) {
        String b = attr(e, "bounds");
        if (!b.isEmpty()) return b;
        return attr(e, "x") + "," + attr(e, "y") + "," + attr(e, "width") + "," + attr(e, "height");
    }

    static String describe(Element e) {
        StringBuilder s = new StringBuilder(e.getTagName());
        String id = idOf(e);
        if (!id.isEmpty()) s.append(" id=").append(id);
        String t = attr(e, "text").isEmpty() ? attr(e, "label") : attr(e, "text");
        if (!t.isEmpty()) s.append(" text='").append(t.length() > 40 ? t.substring(0, 40) + "…" : t).append('\'');
        String b = boundsKey(e);
        if (!b.isEmpty() && !",,,".equals(b)) s.append(" @").append(b);
        return s.toString();
    }

    private void compile(String xp) {
        try {
            compiled.put(xp, xpath.compile(xp));
        } catch (XPathExpressionException e) {
            badXpaths.add(xp);
            LOG.warning("Loader XPath is not valid XPath 1.0 and will be ignored: " + xp);
        }
    }

    /** XPaths that could not be compiled or evaluated locally (surface these in reports). */
    public Set<String> invalidXpaths() {
        return Set.copyOf(badXpaths);
    }

    /** One XPath union of every loader XPath + generic spinner classes, for query-only mode. */
    public String combinedLoaderXpath(boolean ios) {
        List<String> parts = new ArrayList<>();
        for (String xp : compiled.keySet()) parts.add(xp);
        if (config.useGenericLoaderHeuristics) {
            if (ios) {
                parts.add("//XCUIElementTypeActivityIndicator");
                parts.add("//XCUIElementTypeProgressIndicator");
            } else {
                parts.add("//*[contains(@class,'ProgressBar') or contains(@class,'ProgressIndicator')]");
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append(" | ");
            sb.append(p);
        }
        return sb.toString();
    }

    private static boolean matches(Pattern p, String s) {
        return p != null && s != null && !s.isEmpty() && p.matcher(s).matches();
    }

    static String attr(Element e, String name) {
        return e.hasAttribute(name) ? e.getAttribute(name) : "";
    }

    /** Strips characters that are illegal in XML 1.0 (occasionally present in app text). */
    private static String sanitize(String s) {
        StringBuilder out = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = c == 0x9 || c == 0xA || c == 0xD || (c >= 0x20 && c <= 0xD7FF)
                    || (c >= 0xE000 && c <= 0xFFFD) || Character.isSurrogate(c);
            if (!ok) {
                if (out == null) out = new StringBuilder(s.length()).append(s, 0, i);
            } else if (out != null) {
                out.append(c);
            }
        }
        return out == null ? s : out.toString();
    }

    private static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 12; i++) hex.append(String.format("%02x", d[i]));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    // Visible for tests.
    Map<String, XPathExpression> compiledXpaths() {
        return new HashMap<>(compiled);
    }
}
