package dev.ua.ikeepcalm.bedwars.config;

import dev.ua.ikeepcalm.bedwars.MythicBedwars;
import dev.ua.ikeepcalm.bedwars.config.models.source.Language;
import dev.ua.ikeepcalm.bedwars.config.models.source.MessageKind;
import dev.ua.ikeepcalm.bedwars.util.config.LocaleBackfiller;
import lombok.RequiredArgsConstructor;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RequiredArgsConstructor
public class LocaleLoader {

    private static final Language DEFAULT_LANGUAGE = Language.EN;
    private static final List<String> BUNDLED_FILES = List.of("lang-en.yml", "lang-uk.yml");

    private static final String LABEL = "BedWars";
    private static final TextColor ARROW = TextColor.color(0x8B52B8);
    private static final TextColor TEXT = TextColor.color(0xD4C0F0);
    private static final TextColor REFUSAL = TextColor.color(0xFF8080);
    private static final LegacyComponentSerializer CHAT = LegacyComponentSerializer.builder().character('&').hexColors().build();

    private final MythicBedwars plugin;
    private volatile Map<Language, FileConfiguration> locales = Map.of();

    public void loadLocales() {
        File langFolder = new File(plugin.getDataFolder(), "lang");
        langFolder.mkdirs();

        for (String bundled : BUNDLED_FILES) {
            if (!new File(langFolder, bundled).exists()) {
                plugin.saveResource("lang/" + bundled, false);
            }
            List<String> added = LocaleBackfiller.apply(plugin, bundled);
            if (!added.isEmpty()) {
                plugin.getLogger().info(LocaleBackfiller.describe(bundled, added));
            }
        }

        Map<Language, FileConfiguration> loaded = new EnumMap<>(Language.class);
        File[] files = langFolder.listFiles((dir, name) -> name.startsWith("lang-") && name.endsWith(".yml"));
        for (File file : files == null ? new File[0] : files) {
            Language language = Language.fromFileName(file.getName());
            if (language == null) {
                plugin.log("Ignoring unsupported locale file: {}", file.getName());
                continue;
            }
            loaded.put(language, load(file));
        }
        locales = loaded;
    }

    private FileConfiguration load(File file) {
        FileConfiguration config = YamlConfiguration.loadConfiguration(file);
        try (InputStream defaults = plugin.getResource("lang/" + file.getName())) {
            if (defaults != null) {
                config.setDefaults(YamlConfiguration.loadConfiguration(new InputStreamReader(defaults, StandardCharsets.UTF_8)));
            }
        } catch (IOException exception) {
            plugin.getLogger().warning("Could not read the bundled " + file.getName() + ": " + exception.getMessage());
        }
        return config;
    }

    public String getMessage(String key) {
        return getMessage(key, DEFAULT_LANGUAGE);
    }

    public String getMessage(CommandSender recipient, String key) {
        return getMessage(key, localeOf(recipient));
    }

    private String getMessage(String key, Language language) {
        FileConfiguration config = locales.getOrDefault(language, locales.get(DEFAULT_LANGUAGE));
        if (config == null) {
            return "Missing locale: " + language;
        }

        String message = config.getString(key);
        if (message != null) {
            return message;
        }
        return language == DEFAULT_LANGUAGE ? "Missing key: " + key : getMessage(key, DEFAULT_LANGUAGE);
    }

    private List<String> getMessageList(String key, Language language) {
        FileConfiguration config = locales.getOrDefault(language, locales.get(DEFAULT_LANGUAGE));
        if (config == null) {
            return List.of();
        }
        if (!config.isSet(key) && language != DEFAULT_LANGUAGE) {
            return getMessageList(key, DEFAULT_LANGUAGE);
        }
        return config.getStringList(key);
    }

    public Component formatMessage(String key, Object... args) {
        return render(getMessage(key, DEFAULT_LANGUAGE), args);
    }

    public Component formatMessage(CommandSender recipient, String key, Object... args) {
        return render(getMessage(key, localeOf(recipient)), args);
    }

    public void send(CommandSender recipient, MessageKind kind, String key, Object... args) {
        send(recipient, kind, chatMessage(recipient, key, args));
    }

    public void send(CommandSender recipient, MessageKind kind, Component body) {
        if (!(recipient instanceof Player)) {
            recipient.sendMessage(body);
            return;
        }

        Component line = Component.empty();
        if (Bukkit.getPluginManager().isPluginEnabled("Nexo")) {
            line = line.append(Component.text("<glyph:mysterria_chat_" + kind.name().toLowerCase(Locale.ROOT) + ">", NamedTextColor.WHITE)
                    .shadowColor(ShadowColor.none())).append(Component.space());
        }
        recipient.sendMessage(line
                .append(Component.text(LABEL + " ", kind.getColor()))
                .append(Component.text("» ", ARROW))
                .append(body.colorIfAbsent(kind == MessageKind.WARNING ? REFUSAL : TEXT)));
    }

    public Component chatMessage(CommandSender recipient, String key, Object... args) {
        return chat(getMessage(key, localeOf(recipient)), args);
    }

    public List<Component> chatMessageList(CommandSender recipient, String key) {
        return getMessageList(key, localeOf(recipient)).stream().map(LocaleLoader::chat).toList();
    }

    // The lang files keep the sixteen legacy colours; in chat they become the server's own palette.
    public static Component chat(String message, Object... args) {
        return CHAT.deserialize(substitute(message, args)
                .replaceAll("&[78f]", "&#D4C0F0")
                .replaceAll("&[a2]", "&#80FF80")
                .replaceAll("&[c4]", "&#FF8080")
                .replaceAll("&[013569bde]", "&#7EC8E3")
                .replace("&l", ""));
    }

    public Language localeOf(CommandSender recipient) {
        if (recipient instanceof Player player) {
            for (Language language : locales.keySet()) {
                if (language.matches(player.locale())) {
                    return language;
                }
            }
        }
        return DEFAULT_LANGUAGE;
    }

    private Component render(String message, Object... args) {
        String rendered = args.length < 2 ? message : substitute(message, args);
        return LegacyComponentSerializer.legacyAmpersand().deserialize(rendered);
    }

    private static String substitute(String message, Object... args) {
        Map<String, String> values = new HashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            values.put(String.valueOf(args[i]), String.valueOf(args[i + 1]));
        }

        StringBuilder out = new StringBuilder(message.length() + 16);
        int cursor = 0;
        while (cursor < message.length()) {
            int open = message.indexOf('{', cursor);
            int close = open < 0 ? -1 : message.indexOf('}', open + 1);
            if (close < 0) {
                break;
            }

            String value = values.get(message.substring(open + 1, close));
            out.append(message, cursor, open).append(value == null ? message.substring(open, close + 1) : value);
            cursor = close + 1;
        }
        out.append(message, cursor, message.length());
        return out.toString();
    }
}
