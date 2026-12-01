package io.github.returnaction.fitness.challenge;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.Properties;

/** Test JDBC boundary for the two possible outcomes of a disconnected COMMIT. */
public class CommitFaultDriver extends org.postgresql.Driver {
    enum Fault { BEFORE_COMMIT, AFTER_COMMIT, OFFLINE }
    static final ThreadLocal<Fault> fault = new ThreadLocal<>();
    static final String PREFIX = "jdbc:test-fault:";

    @Override
    public boolean acceptsURL(String url) {
        return url != null && url.startsWith(PREFIX);
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        if (!acceptsURL(url)) return null;
        var delegate = new org.postgresql.Driver().connect(url.substring(PREFIX.length()), info);
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class},
            (proxy, method, args) -> {
                var current = fault.get();
                if (current == Fault.OFFLINE && method.getName().startsWith("prepare")) {
                    throw new SQLTransientConnectionException("Test connection unavailable", "08006");
                }
                if ((current == Fault.BEFORE_COMMIT || current == Fault.AFTER_COMMIT) && method.getName().equals("commit")) {
                    if (current == Fault.AFTER_COMMIT) delegate.commit();
                    delegate.abort(Runnable::run);
                    fault.set(Fault.OFFLINE);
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
