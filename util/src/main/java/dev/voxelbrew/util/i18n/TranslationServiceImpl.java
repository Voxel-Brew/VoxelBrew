package dev.voxelbrew.util.i18n;

import dev.voxelbrew.api.i18n.TranslationProvider;
import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.userconfig.UserConfigException;
import dev.voxelbrew.api.userconfig.UserConfigService;
import dev.voxelbrew.util.services.Services;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.MessageFormat;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;

/** Thread-safe translation catalog. Missing languages fall back to English. */
@Slf4j
public final class TranslationServiceImpl implements TranslationService {
    private static final List<Locale> BUNDLED_LOCALES =
            List.of("en", "pl", "fr", "it", "es", "pt", "de", "sv", "nb", "zh", "ja").stream()
                    .map(Locale::forLanguageTag)
                    .toList();

    private static final Map<Locale, Map<String, String>> BUNDLED_TRANSLATIONS = loadBundledTranslations();

    private final Locale locale;

    // Providers, user catalogs, and runtime registrations stay local to each service.
    private final Map<Locale, Map<String, String>> translations = new ConcurrentHashMap<>();

    private record Startup(Locale locale, Path directory, String source) {}

    private static Map<String, Properties> readExternalCatalogs(Path directory) {
        try (var files = Files.list(directory)) {
            return files.filter(path -> Objects.toString(path.getFileName(), "")
                            .matches("messages_[A-Za-z]{2,8}(-[A-Za-z0-9]{1,8})*\\.properties"))
                    .map(TranslationServiceImpl::readExternalCatalog)
                    .flatMap(Optional::stream)
                    .collect(Collectors.toMap(
                            Map.Entry::getKey, Map.Entry::getValue, (previous, next) -> next, TreeMap::new));
        } catch (NoSuchFileException ignored) {
            return Map.of();
        } catch (IOException failure) {
            log.warn("Cannot list translation catalogs in {}", directory, failure);
            return Map.of();
        }
    }

    private static Optional<Map.Entry<String, Properties>> readExternalCatalog(Path path) {
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            var properties = new Properties();
            properties.load(reader);
            String tag = properties.getProperty("language.i18n", "").strip();
            String name = properties.getProperty("language.name", "").strip();
            String filename = Objects.toString(path.getFileName(), "");
            String fileTag = filename.substring(9, filename.length() - 11);
            if (!name.isEmpty()
                    && tag.equalsIgnoreCase(fileTag)
                    && !Locale.forLanguageTag(tag).getLanguage().isEmpty()) {
                return Optional.of(Map.entry(tag.toLowerCase(Locale.ROOT), properties));
            }
            log.warn("Ignoring translation catalog with invalid language metadata: {}", path);
        } catch (IOException | IllegalArgumentException failure) {
            log.warn("Cannot load translation catalog {}", path, failure);
        }
        return Optional.empty();
    }

    private static Startup startup(UserConfigService configuration) {
        Path directory = configuration.homeFolder().resolve("i18n");
        try {
            String language =
                    configuration.readUserConfig("language").orElse("system").strip();
            boolean system = language.isEmpty() || language.equalsIgnoreCase("system");
            Locale selected = system
                    ? Locale.getDefault(Locale.Category.DISPLAY)
                    : new Locale.Builder().setLanguageTag(language).build();
            return new Startup(selected, directory, system ? "system display locale" : "saved language preference");
        } catch (UserConfigException | IllformedLocaleException failure) {
            log.warn("Cannot read language preference; using English", failure);
            log.info(
                    "Selected application language en: English fallback for unreadable or invalid language preference");
            return new Startup(Locale.ENGLISH, directory, null);
        }
    }

    private static Map<Locale, Map<String, String>> loadBundledTranslations() {
        var translations = new HashMap<Locale, Map<String, String>>();
        var loader = TranslationServiceImpl.class.getClassLoader();
        var control = ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES);
        try {
            var indexes = loader.getResources("META-INF/voxelbrew/translations");
            while (indexes.hasMoreElements()) {
                loadBundledIndex(indexes.nextElement(), loader, control, translations);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException("Cannot read bundled translation indexes", failure);
        }
        translations.replaceAll((locale, messages) -> Map.copyOf(messages));
        return Map.copyOf(translations);
    }

    private static void loadBundledIndex(
            URL index,
            ClassLoader loader,
            ResourceBundle.Control control,
            Map<Locale, Map<String, String>> translations)
            throws IOException {
        try (var reader = new BufferedReader(new InputStreamReader(index.openStream(), StandardCharsets.UTF_8))) {
            reader.lines()
                    .map(String::strip)
                    .filter(catalog -> !catalog.isEmpty() && !catalog.startsWith("#"))
                    .forEachOrdered(catalog -> registerBundledCatalog(catalog, loader, control, translations));
        }
    }

    private static void registerBundledCatalog(
            String catalog,
            ClassLoader loader,
            ResourceBundle.Control control,
            Map<Locale, Map<String, String>> translations) {
        for (Locale language : BUNDLED_LOCALES) {
            String resource = control.toResourceName(control.toBundleName(catalog, language), "properties");
            if (loader.getResource(resource) == null) continue;
            var bundle = ResourceBundle.getBundle(catalog, language, loader, control);
            var messages = translations.computeIfAbsent(language, ignored -> new HashMap<>());
            bundle.keySet().forEach(key -> messages.put(key, bundle.getString(key)));
        }
    }

    private static String bundledTranslation(Locale language, String key) {
        return BUNDLED_TRANSLATIONS.getOrDefault(language, Map.of()).get(key);
    }

    public TranslationServiceImpl() {
        this(startup(Services.load(UserConfigService.class)));
    }

    private TranslationServiceImpl(Startup startup) {
        this(startup.locale(), startup.directory());
        logLanguageSelection(startup);
    }

    TranslationServiceImpl(@NonNull Locale locale, Path directory) {
        var catalogs = loadCatalogs(directory);
        catalogs.forEach(this::registerExternalCatalog);
        this.locale = selectLocale(locale, catalogs);
    }

    private Locale selectLocale(Locale locale, Map<String, Properties> catalogs) {
        String requested = locale.toLanguageTag().toLowerCase(Locale.ROOT);
        Properties external = catalogs.get(requested);
        if (external == null && !requested.contains("-")) {
            external = catalogs.entrySet().stream()
                    .filter(entry -> entry.getKey().startsWith(requested + "-"))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse(null);
        }
        if (external != null) return Locale.forLanguageTag(external.getProperty("language.i18n"));
        if (supports(locale)) return locale;
        Locale language = Locale.forLanguageTag(locale.getLanguage());
        // Older system locale settings use the Norwegian macrolanguage tag for Bokmål.
        if (language.getLanguage().equals("no")) return Locale.forLanguageTag("nb");
        return supports(language) ? language : Locale.ENGLISH;
    }

    private boolean supports(Locale language) {
        return BUNDLED_TRANSLATIONS.containsKey(language) || translations.containsKey(language);
    }

    private Map<String, Properties> loadCatalogs(Path directory) {
        for (var provider : ServiceLoader.load(TranslationProvider.class)) {
            provider.getTranslations()
                    .forEach((language, messages) ->
                            messages.forEach((key, value) -> registerTranslation(language, key, value)));
        }
        return readExternalCatalogs(directory);
    }

    private void logLanguageSelection(Startup startup) {
        if (startup.source() == null) return;
        if (startup.locale().getLanguage().equals(currentLocale().getLanguage())) {
            log.info(
                    "Selected application language {} from {} ({})",
                    currentLocale().toLanguageTag(),
                    startup.source(),
                    startup.locale().toLanguageTag());
        } else {
            log.info(
                    "Selected application language en: English fallback for unset or unsupported {} ({})",
                    startup.source(),
                    startup.locale().toLanguageTag());
        }
    }

    private void registerExternalCatalog(String tag, Properties properties) {
        Locale language = Locale.forLanguageTag(tag);
        properties
                .stringPropertyNames()
                .forEach(key -> registerTranslation(language, key, properties.getProperty(key)));
    }

    private String lookup(Locale language, String key) {
        var override = translations.getOrDefault(language, Map.of()).get(key);
        return override == null ? bundledTranslation(language, key) : override;
    }

    @Override
    public String registerTranslation(@NonNull Locale locale, @NonNull String key, @NonNull String text) {
        var previous = translations
                .computeIfAbsent(locale, ignored -> new ConcurrentHashMap<>())
                .put(key, text);
        return previous == null ? bundledTranslation(locale, key) : previous;
    }

    @Override
    public Locale currentLocale() {
        return locale;
    }

    @Override
    public Set<Locale> supportedLocales() {
        var locales = new HashSet<>(BUNDLED_TRANSLATIONS.keySet());
        locales.addAll(translations.keySet());
        return Set.copyOf(locales);
    }

    @Override
    public void addSupportedLocale(@NonNull Locale locale) {
        translations.computeIfAbsent(locale, ignored -> new ConcurrentHashMap<>());
    }

    private String pattern(String key) {
        String value = lookup(locale, key);
        if (value == null) value = lookup(Locale.forLanguageTag(locale.getLanguage()), key);
        return value != null ? value : lookup(defaultLocale(), key);
    }

    @Override
    public Map<String, String> languages() {
        var names = new TreeMap<String, String>();
        var locales = supportedLocales();
        for (Locale language : locales) {
            String tag = Objects.requireNonNullElse(lookup(language, "language.i18n"), language.toLanguageTag());
            Locale taggedLocale = Locale.forLanguageTag(tag);
            // A catalog alias must not hide a separately registered locale.
            if (!language.equals(taggedLocale) && locales.contains(taggedLocale)) {
                tag = language.toLanguageTag();
            }
            names.put(
                    tag,
                    Objects.requireNonNullElse(lookup(language, "language.name"), language.getDisplayName(language)));
        }
        return Collections.unmodifiableMap(names);
    }

    @Override
    public Optional<String> tryTranslate(String key, Object... arguments) {
        return Optional.ofNullable(pattern(key))
                .map(pattern -> arguments.length == 0 ? pattern : new MessageFormat(pattern, locale).format(arguments));
    }
}
