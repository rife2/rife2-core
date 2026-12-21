/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.tools;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import rife.config.RifeConfig;
import rife.resources.ResourceFinderClasspath;
import rife.resources.exceptions.ResourceFinderErrorException;

import java.io.IOException;
import java.net.URL;
import java.net.URLDecoder;
import java.text.MessageFormat;
import java.util.regex.Pattern;

public class Localization {
    public static final Pattern URL_PATTERN = Pattern.compile("(?:\\s*(\\w+):((?!//)[^,]+)\\s*)|(?:\\s*([^,]+)\\s*)");

    // the files that a requested locale was found in, kept for the most
    // recent locales only, since a request can ask for any locale at all
    private static final int RESOURCE_BUNDLE_LOCALES_KEPT = 256;
    private static final Map<String, FoundChain> resourceBundleChains_ = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        protected boolean removeEldestEntry(Map.Entry<String, FoundChain> eldest) {
            return size() > RESOURCE_BUNDLE_LOCALES_KEPT;
        }
    });
    // the bundles go by the files they're read from, shared by every locale
    // that finds the same ones
    private static final Map<String, ResourceBundle> resourceBundlesOpened_ = new ConcurrentHashMap<>();
    private static final Map<String, Long> resourceBundleModificationTimes_ = new ConcurrentHashMap<>();

    // when the files of a requested locale were last looked for
    private record FoundChain(String key, long checked) {
    }
    private static volatile long resourceBundleChecksExpired_ = 0;

    public static String extractLocalizedUrl(String url) {
        if (null == url) {
            return null;
        }

        if (!url.contains(":")) {
            return url;
        } else {
            var matcher = URL_PATTERN.matcher(url);
            String localized_url = null;

            var default_lang = RifeConfig.tools().getDefaultLanguage();
            String fallback_url = null;

            String group_lang = null;
            String group_url = null;
            String group_fallback = null;
            while (matcher.find()) {
                if (3 == matcher.groupCount()) {
                    group_lang = matcher.group(1);
                    group_url = matcher.group(2);
                    group_fallback = matcher.group(3);

                    if (group_fallback != null) {
                        fallback_url = group_fallback;
                    } else if (group_url != null &&
                        default_lang != null &&
                        default_lang.equals(group_lang)) {
                        localized_url = group_url;
                        break;
                    }
                }
            }

            if (null == localized_url) {
                localized_url = fallback_url;
            }

            return localized_url;
        }
    }

    public static char getChar(String key) {
        return getChar(null, key, null, null);
    }

    public static char getChar(String key, String language) {
        return getChar(null, key, language, null);
    }

    public static char getChar(String key, String language, String country) {
        return getString(null, key, null, language, country).charAt(0);
    }

    public static char getChar(String basename, String key, String language, String country) {
        return getString(basename, key, null, language, country).charAt(0);
    }

    public static String getString(String key) {
        return getString(null, key, null, null, null);
    }

    public static String getString(String key, Object[] parameters) {
        return getString(null, key, parameters, null, null);
    }

    public static String getString(String key, String language) {
        return getString(null, key, null, language, null);
    }

    public static String getString(String key, Object[] parameters, String language) {
        return getString(null, key, parameters, language, null);
    }

    public static String getString(String key, String language, String country) {
        return getString(null, key, null, language, country);
    }

    public static String getString(String key, Object[] parameters, String language, String country) {
        return getString(null, key, parameters, language, country);
    }

    public static String getString(String basename, String key, String language, String country) {
        return getString(basename, key, null, language, country);
    }

    public static String getString(String basename, String key, Object[] parameters, String language, String country) {
        var resource_bundle = getResourceBundle(basename, language, country);

        if (null != resource_bundle) {
            String result = null;

            if (null == parameters) {
                try {
                    result = resource_bundle.getString(key);
                } catch (MissingResourceException e) {
                    return key;
                }
            } else {
                String pattern_string = null;

                try {
                    pattern_string = resource_bundle.getString(key);
                } catch (MissingResourceException e) {
                    return key;
                }

                // a locale given afterwards wouldn't reach the formats of {0,number} or {0,date}
                var locale = holding(resource_bundle, key).getLocale();
                var formatter = null == locale ? new MessageFormat(pattern_string) : new MessageFormat(pattern_string, locale);
                result = formatter.format(parameters);
            }

            return result;
        } else {
            return key;
        }
    }

    /**
     * Retrieves the text of a key from the first of several resource bundles
     * that holds it, the way a template looks up its {@code l10n:} values.
     * <p>This lets the bundles of an application give their own text for
     * some of the keys of another set of bundles, with the others keeping
     * their original text.
     * <p>When parameters are provided, the text is formatted with
     * {@link MessageFormat} in the locale of the text, as
     * {@link #getTextLocale getTextLocale} gives it.
     *
     * @param bundles    the resource bundles, in the order that they're searched
     * @param key        the key of the text
     * @param parameters the parameters of the text; or {@code null} when it
     *                   isn't formatted
     * @return the text; or the key when none of the bundles holds it
     * @since 1.11.0
     */
    public static String getString(Collection<ResourceBundle> bundles, String key, Object[] parameters) {
        if (null == key) throw new IllegalArgumentException("key can't be null.");

        if (bundles != null) {
            for (var bundle : bundles) {
                if (null == bundle) {
                    continue;
                }
                String text;
                try {
                    text = bundle.getString(key);
                } catch (MissingResourceException e) {
                    continue;
                }
                if (null == parameters) {
                    return text;
                }
                return new MessageFormat(text, textLocale(bundle, key)).format(parameters);
            }
        }

        return key;
    }

    /**
     * Retrieves the locale that the text of a key is written in, from the
     * first of several resource bundles that holds it.
     * <p>That's the locale of the file in the bundle's chain that holds the
     * text, so a text that a language file leaves to its base file isn't
     * taken to be in that language. A base file is in the default locale.
     *
     * @param bundles the resource bundles, in the order that they're searched
     * @param key     the key of the text
     * @return the locale of the text; or {@code null} when none of the
     * bundles holds it
     * @see #getLocale()
     * @since 1.11.0
     */
    public static Locale getTextLocale(Collection<ResourceBundle> bundles, String key) {
        if (null == key) throw new IllegalArgumentException("key can't be null.");

        if (bundles != null) {
            for (var bundle : bundles) {
                if (bundle != null && bundle.containsKey(key)) {
                    return textLocale(bundle, key);
                }
            }
        }

        return null;
    }

    private static Locale textLocale(ResourceBundle bundle, String key) {
        var locale = holding(bundle, key).getLocale();
        return null == locale || locale.getLanguage().isEmpty() ? getLocale() : locale;
    }

    // the bundle of the chain that holds the key itself
    private static ResourceBundle holding(ResourceBundle bundle, String key) {
        return bundle instanceof ReloadingBundle reloading ? reloading.holding(key) : bundle;
    }

    public static Locale getLocale() {
        return getLocale(null, null);
    }

    public static Locale getLocale(String language) {
        return getLocale(language, null);
    }

    public static Locale getLocale(String language, String country) {
        if (null == language) {
            language = RifeConfig.tools().getDefaultLanguage();
        }

        if (null == country) {
            country = RifeConfig.tools().getDefaultCountry();
        }

        Locale locale = null;
        if (null != language) {
            if (null == country) {
                locale = new Locale(language);
            } else {
                locale = new Locale(language, country);
            }
        }

        return locale;
    }

    public static ResourceBundle getResourceBundle(String basename) {
        return getResourceBundle(basename, null, null);
    }

    public static ResourceBundle getResourceBundle(String basename, String language) {
        return getResourceBundle(basename, language, null);
    }

    public static ResourceBundle getResourceBundle(String basename, String language, String country) {
        if (null == basename) {
            basename = RifeConfig.tools().getDefaultResourceBundle();
        }

        var locale = getLocale(language, country);

        var result = getResourceBundle(basename, locale);
        if (null == result) {
            result = getResourceBundle(basename, Locale.ENGLISH);
        }

        return result;
    }

    /**
     * Makes the next lookup of each resource bundle check whether its
     * source changed, even when it was checked less than the auto reload
     * delay ago.
     *
     * @since 1.11.0
     */
    public static void expireResourceBundleChecks() {
        resourceBundleChecksExpired_ = System.currentTimeMillis();
    }

    static int resourceBundleLocalesKept() {
        return resourceBundleChains_.size();
    }

    // a check made at the moment of an expiry may have read the source just before it changed
    private static boolean checkedRecently(long lastCheck) {
        return lastCheck > resourceBundleChecksExpired_ &&
               System.currentTimeMillis() - lastCheck <= RifeConfig.global().getAutoReloadDelay();
    }

    public static ResourceBundle getResourceBundle(String basename, Locale locale) {
        ResourceBundle result = null;
        if (null != locale) {
            var most_detailed_candidate = basename + "_" + locale;

            // see if the resource bundle reload is deactivated and thus fetch a previous copy without
            // looking up the resource
            var known_chain = resourceBundleChains_.get(most_detailed_candidate);
            if (known_chain != null &&
                (!RifeConfig.tools().getResourceBundleAutoReload() ||
                 checkedRecently(known_chain.checked()))) {
                result = resourceBundlesOpened_.get(known_chain.key());

                if (result != null) {
                    return result;
                }
            }

            // like ResourceBundle.getBundle, the default locale is only used
            // when the requested one has nothing more specific than the base
            var chain = localeBundleChain(basename, locale);
            if (chain.isEmpty()) {
                chain = localeBundleChain(basename, Locale.getDefault());
            }
            if (chain.isEmpty() || !(chain.get(chain.size() - 1) instanceof ResourceBundle)) {
                var base = findBundle(basename);
                if (base != null) {
                    chain.add(base);
                }
            }

            if (chain.isEmpty()) {
                return null;
            }
            if (chain.get(0) instanceof ResourceBundle bundle) {
                return bundle;
            }

            var chain_id = new StringBuilder(basename);
            for (var entry : chain) {
                chain_id.append('|').append(entry instanceof URL resource ? resource.toString() : entry.getClass().getName());
            }
            var chain_key = chain_id.toString();
            resourceBundleChains_.put(most_detailed_candidate, new FoundChain(chain_key, System.currentTimeMillis()));

            long modification_time = -1;
            if (RifeConfig.tools().getResourceBundleAutoReload()) {
                for (var entry : chain) {
                    if (entry instanceof URL resource) {
                        try {
                            modification_time = Math.max(modification_time, ResourceFinderClasspath.instance().getModificationTime(resource));
                        } catch (ResourceFinderErrorException e) {
                            // don't do anything, the modification time will simply be negative
                        }
                    }
                }
            }

            var previous_modification = resourceBundleModificationTimes_.get(chain_key);
            var previous_result = resourceBundlesOpened_.get(chain_key);
            if (previous_modification != null && previous_result != null &&
                modification_time <= previous_modification) {
                return previous_result;
            }

            ResourceBundle parent = null;
            for (var i = chain.size() - 1; i >= 0; i--) {
                if (chain.get(i) instanceof ResourceBundle bundle) {
                    parent = bundle;
                } else {
                    try {
                        var bundle = new ReloadingBundle((URL) chain.get(i), bundleLocale(basename, (URL) chain.get(i)));
                        bundle.setParentBundle(parent);
                        parent = bundle;
                    } catch (IOException e) {
                        // leave out a bundle that can't be read
                    }
                }
            }

            if (parent != null) {
                resourceBundleModificationTimes_.put(chain_key, modification_time);
                resourceBundlesOpened_.put(chain_key, parent);
            }
            result = parent;
        }

        return result;
    }

    // the locale that the name of a bundle's file says it's for, none for
    // the base file
    private static Locale bundleLocale(String basename, URL resource) {
        var path = resource.getPath();
        var name = URLDecoder.decode(path.substring(path.lastIndexOf('/') + 1).replace("+", "%2B"), StandardCharsets.UTF_8);
        if (name.endsWith(".properties")) {
            name = name.substring(0, name.length() - ".properties".length());
        }
        var base = basename.substring(Math.max(basename.lastIndexOf('.'), basename.lastIndexOf('/')) + 1);
        if (!name.startsWith(base + "_")) {
            return null;
        }
        var parts = name.substring(base.length() + 1).split("_", 3);
        return new Locale(parts[0], parts.length > 1 ? parts[1] : "", parts.length > 2 ? parts[2] : "");
    }

    // each found bundle is the parent of the previous one, a bundle class
    // can't be given a parent so it ends the chain
    private static List<Object> localeBundleChain(String basename, Locale locale) {
        var candidates = new ArrayList<String>();
        var id = new StringBuilder(basename);
        for (var part : new String[]{locale.getLanguage(), locale.getCountry(), locale.getVariant()}) {
            if (part.isEmpty()) {
                continue;
            }
            id.append('_').append(part);
            candidates.add(0, id.toString());
        }

        var chain = new ArrayList<Object>();
        for (var candidate : candidates) {
            var bundle = findBundle(candidate);
            if (bundle != null) {
                chain.add(bundle);
                if (bundle instanceof ResourceBundle) {
                    break;
                }
            }
        }
        return chain;
    }

    private static Object findBundle(String id) {
        var class_bundle = instantiateBundleClass(id);
        if (class_bundle != null) {
            return class_bundle;
        }
        return ResourceFinderClasspath.instance().getResource(id.replace('.', '/') + ".properties");
    }

    private static ResourceBundle instantiateBundleClass(String name) {
        try {
            var resource_class = Localization.class.getClassLoader().loadClass(name);
            if (ResourceBundle.class.isAssignableFrom(resource_class)) {
                return (ResourceBundle) resource_class.getDeclaredConstructor().newInstance();
            }
        } catch (ReflectiveOperationException | LinkageError e) {
            // not a bundle class
        }
        return null;
    }
}

class ReloadingBundle extends ResourceBundle {
    private final Properties properties_;
    private final Locale locale_;

    ReloadingBundle(URL resource, Locale locale)
    throws IOException {
        locale_ = locale;
        properties_ = new Properties();
        var connection = resource.openConnection();
        connection.setUseCaches(false);
        try (var read = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
            properties_.load(read);
        }
    }

    protected Object handleGetObject(String key) {
        return getProperties().get(key);
    }

    public Locale getLocale() {
        return locale_;
    }

    protected Properties getProperties() {
        return properties_;
    }

    void setParentBundle(ResourceBundle parent) {
        setParent(parent);
    }

    ResourceBundle holding(String key) {
        if (getProperties().containsKey(key) || null == parent) {
            return this;
        }
        return parent instanceof ReloadingBundle reloading ? reloading.holding(key) : parent;
    }

    public Enumeration<String> getKeys() {
        var keys = new LinkedHashSet<String>();
        for (var key : properties_.keySet()) {
            keys.add(key.toString());
        }
        if (parent != null) {
            keys.addAll(Collections.list(parent.getKeys()));
        }
        return Collections.enumeration(keys);
    }
}