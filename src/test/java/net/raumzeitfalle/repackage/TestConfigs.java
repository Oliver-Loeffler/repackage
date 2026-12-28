package net.raumzeitfalle.repackage;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig.*;

public final class TestConfigs {

    public static final String UPGRADE_CODE = "12345678-90AB-CDEF-1234-567890ABCDEF";

    private TestConfigs() {
    }

    public static InstallerConfig config(Scope scope, List<Shortcut> shortcuts, List<EnvironmentVariable> environment,
            List<ExtraItem> extras, Dialogs dialogs, Zip zip) {
        return new InstallerConfig("My App", "Acme", "1.2.3", UPGRADE_CODE, scope, Arch.X64, UserLocation.LOCAL,
                "Acme/My App", "", "", "", null, shortcuts, environment, extras, null, null, null, null, null, dialogs, null,
                zip);
    }

    /** The same configuration except for one of its settings. */
    public static InstallerConfig with(InstallerConfig config, String setting, Object value) {
        List<Class<?>> types = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        try {
            for (RecordComponent component : InstallerConfig.class.getRecordComponents()) {
                types.add(component.getType());
                values.add(component.getAccessor().invoke(config));
                if (component.getName().equals(setting)) {
                    values.set(values.size() - 1, value);
                    setting = null;
                }
            }
            if (setting != null) {
                throw new AssertionError("There is no setting " + setting);
            }
            return InstallerConfig.class.getConstructor(types.toArray(Class[]::new)).newInstance(values.toArray());
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    public static InstallerConfig with(InstallerConfig config, Packaging packaging) {
        return with(config, "packaging", packaging);
    }

    public static InstallerConfig withIcon(InstallerConfig config, String path, Upload upload) {
        return with(with(config, "iconPath", path), "iconUpload", upload);
    }

    public static InstallerConfig withFileName(InstallerConfig config, String fileName) {
        return with(config, "fileName", fileName);
    }

    public static InstallerConfig withExecutions(InstallerConfig config, Execution... executions) {
        return with(config, "executions", List.of(executions));
    }

    public static InstallerConfig withFonts(InstallerConfig config, Font... fonts) {
        return with(config, "fonts", List.of(fonts));
    }

    public static InstallerConfig withCleanup(InstallerConfig config, String... directories) {
        return with(config, "cleanup", Arrays.stream(directories).map(Cleanup::new).toList());
    }

    public static InstallerConfig withFeatures(InstallerConfig config, Feature... features) {
        return with(config, "features", List.of(features));
    }

    /** @param folders a path and the ID of a feature for each of them */
    public static InstallerConfig withFeatureFolders(InstallerConfig config, String... folders) {
        return with(config, "featureFolders", IntStream.range(0, folders.length / 2)
                .mapToObj(i -> new FeatureFolder(folders[2 * i], folders[2 * i + 1])).toList());
    }

    public static InstallerConfig withZip(boolean stripRoot, String... paths) {
        return config(Scope.PER_USER, List.of(), List.of(), List.of(), null, zip(stripRoot, paths));
    }

    public static Zip zip(boolean stripRoot, String... paths) {
        return new Zip("app.zip", stripRoot, Arrays.stream(paths).map(p -> new ZipItem(p, 1)).toList());
    }
}
