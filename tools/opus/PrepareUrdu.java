package com.aaris.quran;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/** Reuse the exact runtime ADTS framing before applying the reviewed ayah byte offsets. */
public final class PrepareUrdu {
    public static void main(String[] args) throws Exception {
        for (String row : Files.readAllLines(Path.of(args[2]))) {
            String[] item = row.split(" ");
            UrduAac.rewrap(new File(args[0], item[0] + ".m4a"),
                    new File(args[1], item[0] + ".aac"), Long.parseLong(item[1]));
        }
    }
}
