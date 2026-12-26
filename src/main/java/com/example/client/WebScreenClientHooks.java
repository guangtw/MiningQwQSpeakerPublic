package com.example.client;

import com.example.util.LoadedWorldAccess;
import com.example.block.WebScreenBlockEntity;
import com.example.screen.WebDesktopScreen;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.util.math.BlockPos;

public final class WebScreenClientHooks {
    private WebScreenClientHooks() {
    }

    public static void openConfigScreen(BlockPos pos, String currentUrl) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || pos == null) {
            return;
        }

        client.execute(() -> {
            if (client.world == null) {
                return;
            }
            int clusterW = 1;
            int clusterH = 1;
            BlockPos targetPos = pos;
            String seedUrl = currentUrl;
            if (LoadedWorldAccess.getBlockEntity(client.world, pos) instanceof WebScreenBlockEntity screen) {
                targetPos = screen.getClusterOrigin();
                clusterW = screen.getClusterW();
                clusterH = screen.getClusterH();
                var origin = screen.resolveClientOriginEntity();
                if (origin == null) return;
                seedUrl = origin.getUrl();
            }
            Screen parent = client.currentScreen;
            client.setScreen(new WebDesktopScreen(parent, targetPos, seedUrl, clusterW, clusterH));
        });
    }
}
