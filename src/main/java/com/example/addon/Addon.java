package com.example.addon;

import com.example.addon.modules.AutoChatGames;
import com.example.addon.modules.AutoBlockAim;
import com.example.addon.modules.AutoGG;
import com.example.addon.modules.AutoTranslate;
import com.example.addon.modules.AutoReforge;
import com.example.addon.modules.AutoWoodcutter;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.modules.Modules;

public class Addon extends MeteorAddon {
    @Override
    public void onInitialize() {
        Modules.get().add(new AutoWoodcutter());
        Modules.get().add(new AutoReforge());
        Modules.get().add(new AutoBlockAim());
        Modules.get().add(new AutoTranslate());
        Modules.get().add(new AutoChatGames());
        Modules.get().add(new AutoGG());
    }

    @Override
    public String getPackage() {
        return "com.example.addon";
    }
}
