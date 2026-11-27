package ru.hotbarlayout;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

public final class HotbarLayoutClient implements ClientModInitializer {
    private static final int HOTBAR_SIZE = 9;
    private static final int INVENTORY_SIZE = 36;
    private static final int MIN_ACCEPT_SCORE = 100;
    private static final Path SAVE_FILE = FabricLoader.getInstance()
            .getConfigDir().resolve("hotbar-layout.properties");

    private static KeyMapping saveKey;
    private static KeyMapping restoreKey;
    private static List<Entry> savedLayout = List.of();

    @Override
    public void onInitializeClient() {
        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath("hotbarlayout", "controls"));

        saveKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.hotbarlayout.save", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_H, category));
        restoreKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.hotbarlayout.restore", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_K, category));

        loadLayout();
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (saveKey.consumeClick()) save(client);
            while (restoreKey.consumeClick()) restore(client);
        });
    }

    private static void save(Minecraft client) {
        if (client.player == null) return;

        List<Entry> entries = new ArrayList<>(HOTBAR_SIZE);
        for (int i = 0; i < HOTBAR_SIZE; i++) {
            ItemStack stack = client.player.getInventory().getItem(i);
            // This build focuses on non-combat inventory organization.
            entries.add(stack.isEmpty() || !isSupported(stack) ? Entry.empty() : Entry.from(stack));
        }

        try {
            Properties properties = new Properties();
            properties.setProperty("format", "2");
            for (int i = 0; i < HOTBAR_SIZE; i++) {
                Entry entry = entries.get(i);
                properties.setProperty("slot." + i + ".item", entry.itemId);
                properties.setProperty("slot." + i + ".components",
                        Base64.getEncoder().encodeToString(entry.components.getBytes(StandardCharsets.UTF_8)));
                properties.setProperty("slot." + i + ".count", Integer.toString(entry.count));
            }
            Files.createDirectories(SAVE_FILE.getParent());
            try (OutputStream out = Files.newOutputStream(SAVE_FILE)) {
                properties.store(out, "Hotbar Layout v2");
            }
            savedLayout = List.copyOf(entries);
            client.player.displayClientMessage(Component.translatable("message.hotbarlayout.saved"), true);
        } catch (Exception exception) {
            client.player.displayClientMessage(Component.translatable("message.hotbarlayout.save_error"), true);
        }
    }

    private static void restore(Minecraft client) {
        if (client.player == null || client.gameMode == null) return;
        if (client.screen != null) {
            client.player.displayClientMessage(Component.translatable("message.hotbarlayout.close_screen"), true);
            return;
        }
        if (savedLayout.size() != HOTBAR_SIZE) {
            client.player.displayClientMessage(Component.translatable("message.hotbarlayout.no_layout"), true);
            return;
        }

        // Work against a simulated snapshot so earlier swaps cannot invalidate later choices.
        ItemStack[] simulated = new ItemStack[INVENTORY_SIZE];
        for (int i = 0; i < INVENTORY_SIZE; i++) {
            simulated[i] = client.player.getInventory().getItem(i).copy();
        }

        int moved = 0;
        int missing = 0;
        for (int target = 0; target < HOTBAR_SIZE; target++) {
            Entry wanted = savedLayout.get(target);
            if (wanted.empty) continue;

            if (wanted.matchesExactly(simulated[target])) continue;

            int bestIndex = -1;
            int bestScore = Integer.MIN_VALUE;
            for (int source = 0; source < INVENTORY_SIZE; source++) {
                if (source == target || !isSupported(simulated[source])) continue;
                int score = wanted.score(simulated[source]);
                if (score > bestScore) {
                    bestScore = score;
                    bestIndex = source;
                }
            }

            if (bestIndex < 0 || bestScore < MIN_ACCEPT_SCORE) {
                missing++;
                continue;
            }

            int containerSlot = bestIndex < HOTBAR_SIZE ? 36 + bestIndex : bestIndex;
            client.gameMode.handleInventoryMouseClick(
                    client.player.containerMenu.containerId,
                    containerSlot, target, ClickType.SWAP, client.player);

            ItemStack temp = simulated[target];
            simulated[target] = simulated[bestIndex];
            simulated[bestIndex] = temp;
            moved++;
        }

        client.player.displayClientMessage(
                Component.translatable("message.hotbarlayout.restored", moved, missing), true);
    }

    private static boolean isSupported(ItemStack stack) {
        if (stack.isEmpty()) return false;
        String path = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();

        // Exclude combat weapon families in this non-combat build.
        if (path.endsWith("_sword") || path.endsWith("_axe")
                || path.equals("mace") || path.equals("bow")
                || path.equals("crossbow") || path.equals("trident")) {
            return false;
        }
        return true;
    }

    private static void loadLayout() {
        if (!Files.exists(SAVE_FILE)) return;
        try (InputStream in = Files.newInputStream(SAVE_FILE)) {
            Properties properties = new Properties();
            properties.load(in);
            if (!"2".equals(properties.getProperty("format"))) return;

            List<Entry> entries = new ArrayList<>(HOTBAR_SIZE);
            for (int i = 0; i < HOTBAR_SIZE; i++) {
                String item = properties.getProperty("slot." + i + ".item", "");
                String encoded = properties.getProperty("slot." + i + ".components", "");
                int count = Integer.parseInt(properties.getProperty("slot." + i + ".count", "0"));
                String components = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
                entries.add(item.isEmpty() ? Entry.empty() : new Entry(item, components, count, false));
            }
            savedLayout = List.copyOf(entries);
        } catch (Exception ignored) {
            savedLayout = List.of();
        }
    }

    private record Entry(String itemId, String components, int count, boolean empty) {
        static Entry empty() {
            return new Entry("", "", 0, true);
        }

        static Entry from(ItemStack stack) {
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            // Count is intentionally excluded from matching: a stack of 7 and a stack of 16
            // are the same item type. Potion components remain part of the fingerprint.
            return new Entry(id, stack.getComponents().toString(), stack.getCount(), false);
        }

        boolean matchesExactly(ItemStack stack) {
            if (empty || stack.isEmpty()) return empty && stack.isEmpty();
            return itemId.equals(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString())
                    && components.equals(stack.getComponents().toString());
        }

        int score(ItemStack stack) {
            if (empty || stack.isEmpty() || !isSupported(stack)) return Integer.MIN_VALUE;
            String candidateId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            if (!itemId.equals(candidateId)) return Integer.MIN_VALUE;

            String candidateComponents = stack.getComponents().toString();
            if (components.equals(candidateComponents)) return 10_000;

            // Never replace a potion with a different potion effect/profile.
            if (isPotionItem(stack) || isPotionId(itemId)) return Integer.MIN_VALUE;

            Set<String> wantedTokens = tokens(components);
            Set<String> candidateTokens = tokens(candidateComponents);
            int common = 0;
            for (String token : wantedTokens) {
                if (candidateTokens.contains(token)) common++;
            }
            if (wantedTokens.isEmpty()) return MIN_ACCEPT_SCORE;
            return MIN_ACCEPT_SCORE + common * 10
                    - Math.abs(wantedTokens.size() - candidateTokens.size());
        }

        private static boolean isPotionItem(ItemStack stack) {
            return stack.is(Items.POTION) || stack.is(Items.SPLASH_POTION)
                    || stack.is(Items.LINGERING_POTION);
        }

        private static boolean isPotionId(String id) {
            return id.equals("minecraft:potion") || id.equals("minecraft:splash_potion")
                    || id.equals("minecraft:lingering_potion");
        }

        private static Set<String> tokens(String text) {
            Set<String> result = new HashSet<>();
            for (String token : text.split("[,\\[\\]{} ]+")) {
                if (!token.isBlank()) result.add(token.trim());
            }
            return result;
        }
    }
}
