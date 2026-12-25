package dev.ua.ikeepcalm.bedwars.config.models.source;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import net.kyori.adventure.text.format.TextColor;

@Getter
@RequiredArgsConstructor
public enum MessageKind {

    FATE(TextColor.color(0xD0A4FF)),
    WARNING(TextColor.color(0xFF8669)),
    REWARD(TextColor.color(0xFFCF72)),
    INFO(TextColor.color(0x7EDDF9));

    private final TextColor color;
}
