/*
 * Copyright (C) 2012 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.futo.inputmethod.latin.utils;

import android.util.Log;

import org.futo.inputmethod.latin.define.JniLibName;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

public final class JniUtils {
    private static final String TAG = JniUtils.class.getSimpleName();

    /** The same library for arm64 CPUs with dot-product and half-float instructions. */
    private static final String FAST_LIB_NAME = JniLibName.JNI_LIB_NAME + "_v82";

    static {
        if (!cpuRunsFastLibrary() || !load(FAST_LIB_NAME)) {
            load(JniLibName.JNI_LIB_NAME);
        }
    }

    private static boolean load(final String name) {
        try {
            System.loadLibrary(name);
            return true;
        } catch (UnsatisfiedLinkError ule) {
            Log.e(TAG, "Could not load native library " + name, ule);
            return false;
        }
    }

    /**
     * Whether every core has the instructions the fast library is built with. The kernel lists
     * only features all cores share; anything unreadable means the plain library.
     */
    private static boolean cpuRunsFastLibrary() {
        final List<String> needed =
                Arrays.asList("asimddp", "asimdhp", "fphp", "atomics", "asimdrdm", "crc32");
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/cpuinfo"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("Features")) {
                    return Arrays.asList(line.split("\\s+")).containsAll(needed);
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "Could not read the CPU's features", e);
        }
        return false;
    }

    private JniUtils() {
        // This utility class is not publicly instantiable.
    }

    public static void loadNativeLibrary() {
        // Ensures the static initializer is called
    }
}
