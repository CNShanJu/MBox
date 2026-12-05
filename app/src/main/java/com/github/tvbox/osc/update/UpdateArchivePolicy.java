package com.github.tvbox.osc.update;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.zip.ZipFile;

/** Validate an APK's parsed version against an update provider's optional versionCode. */
final class UpdateArchivePolicy {
    private UpdateArchivePolicy() { }

    /**
     * 已装包名与待装 APK 包名必须完全一致才能覆盖安装。
     * <p>
     * 调试版(包名 {@code .debug} 后缀)与正式版是两个独立应用:调试版的更新只走 dev 预发布通道的
     * debug 包(同名可直接覆盖),不再接受正式包 —— 以前的"debug 可装正式包"会让更新变成装上一个
     * 新的正式版应用,调试版本体反而没升。
     */
    static boolean acceptsPackageName(String installedPackage, String archivePackage) {
        if (installedPackage == null || archivePackage == null || archivePackage.isEmpty()) return false;
        return installedPackage.equals(archivePackage);
    }

    static boolean acceptsVersion(int expectedVersion, int archiveVersion) {
        return archiveVersion > 0 && (expectedVersion <= 0 || archiveVersion == expectedVersion);
    }

    /** A short APK response with a ZIP header but no ZIP directory can still be resumed. */
    static boolean isLikelyInterruptedApk(File file) {
        if (file == null || file.length() < 4) return false;
        try (FileInputStream input = new FileInputStream(file)) {
            if (input.read() != 'P' || input.read() != 'K' || input.read() != 3 || input.read() != 4) {
                return false;
            }
        } catch (IOException error) {
            return false;
        }
        try (ZipFile ignored = new ZipFile(file)) {
            return false;
        } catch (IOException incompleteZip) {
            return true;
        }
    }
}
