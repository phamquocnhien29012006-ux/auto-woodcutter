package com.example.addon;

import com.example.addon.modules.AutoWoodcutter;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.modules.Modules;

public class Addon extends MeteorAddon {
    @Override
    public void onInitialize() {
        Modules.get().add(new AutoWoodcutter());
    }

    @Override
    public String getPackage() {
        return "com.example.addon";
    }
}
