package fr.copieconforme.client.render;

import com.mojang.authlib.GameProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.world.entity.player.PlayerModelPart;

import java.util.UUID;

/** « Joueur » jamais ajouté au monde : il porte la skin du joueur copié et le pseudo choisi par l'Imitateur. */
public class DummyPlayer extends RemotePlayer {
    private final UUID skinOwner;

    public DummyPlayer(ClientLevel level, GameProfile profile, UUID skinOwner) {
        super(level, profile);
        this.skinOwner = skinOwner;
    }

    @Override
    public PlayerSkin getSkin() {
        ClientPacketListener connection = Minecraft.getInstance().getConnection();
        PlayerInfo info = connection != null ? connection.getPlayerInfo(this.skinOwner) : null;
        return info != null ? info.getSkin() : DefaultPlayerSkin.get(this.skinOwner);
    }

    @Override
    public boolean isModelPartShown(PlayerModelPart part) {
        return true;
    }

    @Override
    public boolean isSpectator() {
        return false;
    }

    @Override
    public boolean isCreative() {
        return false;
    }
}
