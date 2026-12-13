package io.github.returnaction.fitness.challenge;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.List;
import java.util.Properties;

/** Test JDBC boundary for the two possible outcomes of a disconnected COMMIT. */
public class CommitFaultDriver extends org.postgresql.Driver {
    enum Fault { BEFORE_COMMIT, AFTER_COMMIT, OFFLINE }
    static final ThreadLocal<Fault> fault = new ThreadLocal<>();
    static final ThreadLocal<List<String>> preparedStatements = new ThreadLocal<>();
    static final String PREFIX = "jdbc:test-fault:";

    @Override
    public boolean acceptsURL(String url) {
        return url != null && url.startsWith(PREFIX);
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        if (!acceptsURL(url)) return null;
        Connection delegate = new org.postgresql.Driver().connect(url.substring(PREFIX.length()), info);
        String directory = System.getenv("FITNESS_TEST_COMMIT_FAULT_DIR");
        Path signals = directory == null ? null : Path.of(directory);
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class},
            (proxy, method, args) -> {
                Fault current = fault.get();
                if (method.getName().equals("prepareStatement") && args[0] instanceof String sql) {
                    List<String> statements = preparedStatements.get();
                    if (statements != null) {
                        statements.add(sql);
                    }
                }
                if (signals != null && method.getName().equals("prepareStatement")
                        && args[0] instanceof String sql && sql.startsWith("insert into challenges ")) {
                    // Arm this transaction alone, after the reserve has committed in Coins.
                    for (Fault point : new Fault[]{Fault.BEFORE_COMMIT, Fault.AFTER_COMMIT}) {
                        if (Files.exists(signals.resolve(point.name()))) {
                            fault.set(point);
                        }
                    }
                }
                if (method.getName().startsWith("prepare") && (current == Fault.OFFLINE
                        || signals != null && Files.exists(signals.resolve("OFFLINE")))) {
                    throw new SQLTransientConnectionException("Test connection unavailable", "08006");
                }
                if ((current == Fault.BEFORE_COMMIT || current == Fault.AFTER_COMMIT) && method.getName().equals("commit")) {
                    if (current == Fault.AFTER_COMMIT) delegate.commit();
                    delegate.abort(Runnable::run);
                    if (signals == null) {
                        fault.set(Fault.OFFLINE);
                    } else {
                        Files.move(signals.resolve(current.name()), signals.resolve("OFFLINE"),
                            StandardCopyOption.ATOMIC_MOVE);
                        fault.remove();
                    }
                    throw new SQLTransientConnectionException("Test commit acknowledgement lost", "08006");
                }
                try {
                    return method.invoke(delegate, args);
                } catch (InvocationTargetException ex) {
                    throw ex.getCause();
                }
            });
    }
}
