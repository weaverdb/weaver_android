/*-------------------------------------------------------------------------
 *
 *
 * Copyright (c) 2024, Myron Scott  <myron@weaverdb.org>
 *
 * All rights reserved.
 * Use of this source code is governed by a BSD-style
 * license that can be found in the LICENSE file.
 *
 *-------------------------------------------------------------------------
 */

package org.weaverdb.android;

import android.util.Log;

import org.weaverdb.DBReference;
import org.weaverdb.ExecutionException;
import org.weaverdb.WeaverInitializer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Properties;
import java.util.stream.Stream;
import java.util.concurrent.atomic.AtomicReference;

public class DBHome {
    private static final AtomicReference<Path> singleInstance = new AtomicReference<>();
    /** File in the data directory naming the weaverdb commit that created it. */
    static final String ENGINE_FILE = "WEAVER_ENGINE";

    /**
     * Delete the files of the entire database install.  This cannot be reversed.
     * @param home Absolute path to where the database will be removed
     * @throws Exception
     */
    public static void eraseInstance(Path home) throws Exception {
        Path dbhome = home.resolve("dbhome");
        if (singleInstance.get() != null) {
            throw new ExecutionException("db still running, close it first");
        }
        if (Files.exists(dbhome)) {
            deleteTree(dbhome);
        }
    }

    /**
     * connect to a database namespace in the installation.  If the database does not
     * exist, it will be created
     * @param db name of the database
     * @return reference to the database
     */
    public static DBReference connect(String db) {
        checkIfStarted();
        if (!dbExists(db)) {
            if (!createDB(db)) {
                throw new RuntimeException("unable to create database " + db);
            }
        }
        return DBReference.connect(db);
    }

    /**
     * Check if the desired database exists
     * @param name name of the target database
     * @return true if the database exists
     */
    public static boolean dbExists(String name) {
        Path db = singleInstance.get();
        if (db != null) {
            return Files.exists(db.resolve("base").resolve(name));
        }
        return false;
    }

    /**
     * Create a database in the current database installation
     * @param name create a database to be accessed on connect
     * @return true if the database was created
     */
    public static boolean createDB(String name) {
        checkIfStarted();
        if (!dbExists(name)) {
            try (DBReference c = org.weaverdb.DBReference.connect("template1")) {
                c.execute("create database " + name);
                return true;
            } catch (ExecutionException ee) {
                Log.e("DBHOME", "unable to create database", ee);
                return false;
            }
        }
        return false;
    }

    /**
     * drop a database from the installation
     * @param name name of the database to drop
     * @return true if the database was successfully dropped
     */
    public static boolean dropDB(String name) {
        checkIfStarted();
        if (dbExists(name)) {
            try (DBReference c = org.weaverdb.DBReference.connect("template1")) {
                c.execute("drop database " + name);
                return true;
            } catch (ExecutionException ee) {
                Log.e("DBHOME", "unable to drop database", ee);
                return false;
            }
        }
        return false;
    }

    /**
     * Start the single database instance at the supplied installation
     * path.  If the install does not exist at the supplied path, the
     * the root database will attempt to be exploded in place before starting
     * @param home absolute path location of the database
     * @return true if the instance was successfully started
     * @throws IOException
     */
    public static boolean startInstance(Path home) throws IOException {
        boolean created = false;
        if (!home.isAbsolute()) {
            throw new RuntimeException("the path to the database instance must be an absolute path");
        }
        Path dbhome = home.resolve("dbhome");
        if (singleInstance.compareAndSet(null, dbhome)) {
            if (!Files.exists(dbhome)) {
                unpackDBHome(home);
                created = true;
            } else {
                checkEngine(dbhome);
            }
            Properties prop = new Properties();
            prop.setProperty("datadir", String.valueOf(home.resolve("dbhome")));
            prop.setProperty("buffercount", "128");
            prop.setProperty("logfile", String.valueOf(home.resolve("weaverlog.log")));

            WeaverInitializer.initialize(prop);
            Runtime.getRuntime().addShutdownHook(new Thread(DBHome::close));
        } else if (!dbhome.equals(singleInstance.get())) {
            throw new IOException("instance already exists at " + singleInstance.get());
        }
        return created;
    }

    /**
     * Attempt to shutdown and close the single instance of Weaver currently running
     */
    public static void close() {
        Path home = singleInstance.get();
        if (home != null && singleInstance.compareAndSet(home, null)) {
            WeaverInitializer.forceShutdown();
            singleInstance.set(null);
        }
    }

    static void unpackDBHome(Path home) throws IOException {
        try (InputStream is = DBHome.class.getResourceAsStream("/dbhome.tar")) {
            unpack(is, home);
        }
    }

    static void unpack(InputStream archive, Path home) throws IOException {
        TarReader tar = new TarReader(archive);
        TarReader.Entry entry;
        while ((entry = tar.next()) != null) {
            Path extractTo = home.resolve(entry.name);
            if (entry.directory) {
                Files.createDirectories(extractTo);
            } else {
                Files.copy(tar.data(), extractTo);
            }
        }
    }

    static void deleteTree(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path p : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) {
                Files.delete(p);
            }
        }
    }

    /**
     * The weaverdb commit that produced the bundled database template.
     * @return the commit id, or null if the template does not record one
     * @throws IOException if the bundled template cannot be read
     */
    public static String bundledEngine() throws IOException {
        try (InputStream is = DBHome.class.getResourceAsStream("/dbhome.tar")) {
            TarReader tar = new TarReader(is);
            TarReader.Entry entry;
            while ((entry = tar.next()) != null) {
                if (entry.name.equals("dbhome/" + ENGINE_FILE)) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    tar.data().transferTo(out);
                    return out.toString(StandardCharsets.UTF_8.name()).trim();
                }
            }
        }
        return null;
    }

    /**
     * The weaverdb commit that created an existing installation.
     * @param home absolute path given to {@link #startInstance(Path)}
     * @return the commit id, or null if the installation predates engine tracking
     * @throws IOException if the marker exists but cannot be read
     */
    public static String installedEngine(Path home) throws IOException {
        Path marker = home.resolve("dbhome").resolve(ENGINE_FILE);
        if (!Files.exists(marker)) {
            return null;
        }
        return new String(Files.readAllBytes(marker), StandardCharsets.UTF_8).trim();
    }

    private static void checkEngine(Path dbhome) throws IOException {
        String installed = installedEngine(dbhome.getParent());
        String bundled = bundledEngine();
        if (bundled != null && !bundled.equals(installed)) {
            Log.w("DBHOME", "database at " + dbhome + " was created by weaverdb "
                    + (installed == null ? "(unknown)" : installed)
                    + " but this library bundles " + bundled
                    + "; the on-disk format may not match");
        }
    }

    private static void checkIfStarted() {
        if (singleInstance.get() == null) {
            throw new RuntimeException("weaver intance not started");
        }
    }
}
