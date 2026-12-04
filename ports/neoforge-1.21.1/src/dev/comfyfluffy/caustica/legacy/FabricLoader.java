package dev.comfyfluffy.caustica.legacy;

import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.fml.loading.LoadingModList;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/** The few loader functions the shared code uses, answered by NeoForge. */
public final class FabricLoader {
    private static final FabricLoader INSTANCE = new FabricLoader();

    public record Container(List<Path> roots) {
        public List<Path> getRootPaths() {
            return roots;
        }
    }

    private FabricLoader() {
    }

    public static FabricLoader getInstance() {
        return INSTANCE;
    }

    public Path getGameDir() {
        return FMLPaths.GAMEDIR.get();
    }

    public Path getConfigDir() {
        return FMLPaths.CONFIGDIR.get();
    }

    public boolean isModLoaded(String id) {
        return LoadingModList.get() != null && LoadingModList.get().getModFileById(id) != null;
    }

    public Optional<Container> getModContainer(String id) {
        if (!isModLoaded(id)) {
            return Optional.empty();
        }
        IModFile file = LoadingModList.get().getModFileById(id).getFile();
        return Optional.of(new Container(List.of(file.getSecureJar().getRootPath())));
    }
}
