package io.flowtrace.sdk.spring;

import io.flowtrace.sdk.core.FlowTraceClient;
import io.flowtrace.sdk.core.SqlParameterMasker;
import io.flowtrace.sdk.core.TraceContext;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

public class FlowTraceDataSourceBeanPostProcessor implements BeanPostProcessor {

    private static final Set<String> PREPARED_EXECUTION_METHODS = Set.of(
            "execute", "executeQuery", "executeUpdate", "executeLargeUpdate", "executeBatch", "executeLargeBatch"
    );

    private static final Set<String> STATEMENT_EXECUTION_METHODS = Set.of(
            "execute", "executeQuery", "executeUpdate", "executeLargeUpdate"
    );

    private final ObjectProvider<FlowTraceClient> clientProvider;
    private final AtomicReference<FlowTraceClient> cachedClient = new AtomicReference<>();

    public FlowTraceDataSourceBeanPostProcessor(FlowTraceClient client) {
        this.clientProvider = null;
        this.cachedClient.set(client);
    }

    public FlowTraceDataSourceBeanPostProcessor(ObjectProvider<FlowTraceClient> clientProvider) {
        this.clientProvider = clientProvider;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof DataSource dataSource && !isFlowTraceProxy(bean)) {
            return wrapDataSource(dataSource);
        }
        return bean;
    }

    public DataSource wrapDataSource(DataSource delegate) {
        if (delegate == null || isFlowTraceProxy(delegate)) {
            return delegate;
        }
        AtomicReference<String> dbSystemRef = new AtomicReference<>();
        return (DataSource) Proxy.newProxyInstance(
                FlowTraceJdbcProxy.class.getClassLoader(),
                new Class<?>[]{DataSource.class, FlowTraceJdbcProxy.class},
                new DataSourceInvocationHandler(delegate, dbSystemRef)
        );
    }

    private FlowTraceClient resolveClient() {
        FlowTraceClient client = cachedClient.get();
        if (client == null && clientProvider != null) {
            client = clientProvider.getIfAvailable();
            if (client != null) {
                cachedClient.compareAndSet(null, client);
            }
        }
        return client;
    }

    private static boolean isFlowTraceProxy(Object bean) {
        return bean instanceof FlowTraceJdbcProxy;
    }

    private static Object invokeDelegate(Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException ex) {
            throw ex.getTargetException();
        }
    }

    private static String detectDbSystem(Connection connection) {
        try {
            DatabaseMetaData metaData = connection.getMetaData();
            if (metaData != null) {
                String product = metaData.getDatabaseProductName();
                if (product != null && !product.isBlank()) {
                    String lower = product.toLowerCase(Locale.ROOT);
                    if (lower.contains("postgres")) return "postgresql";
                    if (lower.contains("h2")) return "h2";
                    if (lower.contains("mysql")) return "mysql";
                    if (lower.contains("mariadb")) return "mariadb";
                    if (lower.contains("oracle")) return "oracle";
                    if (lower.contains("sql server") || lower.contains("microsoft")) return "mssql";
                    if (lower.contains("sqlite")) return "sqlite";
                    return lower.replaceAll("\\s+", "_");
                }
                String url = metaData.getURL();
                if (url != null && url.startsWith("jdbc:")) {
                    String remainder = url.substring(5);
                    int colon = remainder.indexOf(':');
                    if (colon > 0) {
                        return remainder.substring(0, colon).toLowerCase(Locale.ROOT);
                    }
                }
            }
        } catch (Exception ignored) {
            // Best-effort metadata inspection
        }
        return "jdbc";
    }

    private void emitDbSpan(
            String dbSystem,
            String sql,
            Map<Integer, Object> bindParams,
            long startMicros,
            long endMicros,
            Throwable error,
            TraceContext.SpanContext spanContext) {

        FlowTraceClient client = resolveClient();
        if (client == null || !client.getConfig().jdbcCaptureEnabled()) {
            return;
        }
        Map<String, String> extraAttrs = SqlParameterMasker.maskIndexedParameters(
                sql,
                bindParams,
                client.getConfig().includeMaskedJdbcParams(),
                client.getMasker()
        );
        client.recordDbSpan(
                spanContext,
                dbSystem,
                sql,
                null,
                null,
                startMicros,
                endMicros,
                error,
                extraAttrs
        );
    }

    public interface FlowTraceJdbcProxy {
    }

    private final class DataSourceInvocationHandler implements InvocationHandler {
        private final DataSource delegate;
        private final AtomicReference<String> dbSystemRef;

        private DataSourceInvocationHandler(DataSource delegate, AtomicReference<String> dbSystemRef) {
            this.delegate = delegate;
            this.dbSystemRef = dbSystemRef;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("equals".equals(name) && method.getParameterCount() == 1) {
                return proxy == args[0];
            }
            if ("hashCode".equals(name) && method.getParameterCount() == 0) {
                return System.identityHashCode(proxy);
            }
            if ("toString".equals(name) && method.getParameterCount() == 0) {
                return "FlowTraceDataSourceProxy(" + delegate + ")";
            }
            if ("isWrapperFor".equals(name) && args != null && args.length == 1 && args[0] instanceof Class<?> iface) {
                return iface.isInstance(proxy) || delegate.isWrapperFor(iface);
            }
            if ("unwrap".equals(name) && args != null && args.length == 1 && args[0] instanceof Class<?> iface) {
                if (iface.isInstance(proxy)) {
                    return proxy;
                }
                return delegate.unwrap(iface);
            }

            Object result = invokeDelegate(method, delegate, args);
            if ("getConnection".equals(name) && result instanceof Connection conn && !isFlowTraceProxy(conn)) {
                String dbSystem = dbSystemRef.get();
                if (dbSystem == null) {
                    dbSystem = detectDbSystem(conn);
                    dbSystemRef.compareAndSet(null, dbSystem);
                }
                return wrapConnection(conn, dbSystem);
            }
            return result;
        }
    }

    private Connection wrapConnection(Connection delegate, String dbSystem) {
        return (Connection) Proxy.newProxyInstance(
                FlowTraceJdbcProxy.class.getClassLoader(),
                new Class<?>[]{Connection.class, FlowTraceJdbcProxy.class},
                new ConnectionInvocationHandler(delegate, dbSystem)
        );
    }

    private final class ConnectionInvocationHandler implements InvocationHandler {
        private final Connection delegate;
        private final String dbSystem;

        private ConnectionInvocationHandler(Connection delegate, String dbSystem) {
            this.delegate = delegate;
            this.dbSystem = dbSystem;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("equals".equals(name) && method.getParameterCount() == 1) {
                return proxy == args[0];
            }
            if ("hashCode".equals(name) && method.getParameterCount() == 0) {
                return System.identityHashCode(proxy);
            }
            if ("isWrapperFor".equals(name) && args != null && args.length == 1 && args[0] instanceof Class<?> iface) {
                return iface.isInstance(proxy) || delegate.isWrapperFor(iface);
            }
            if ("unwrap".equals(name) && args != null && args.length == 1 && args[0] instanceof Class<?> iface) {
                if (iface.isInstance(proxy)) {
                    return proxy;
                }
                return delegate.unwrap(iface);
            }

            Object result = invokeDelegate(method, delegate, args);
            if ("createStatement".equals(name) && result instanceof Statement stmt && !isFlowTraceProxy(stmt)) {
                return wrapStatement(stmt, dbSystem);
            }
            if ("prepareStatement".equals(name) && result instanceof PreparedStatement ps && !isFlowTraceProxy(ps)) {
                String sql = (args != null && args.length > 0 && args[0] instanceof String s) ? s : null;
                return wrapPreparedStatement(ps, CallableStatement.class.isInstance(ps), sql, dbSystem);
            }
            if ("prepareCall".equals(name) && result instanceof CallableStatement cs && !isFlowTraceProxy(cs)) {
                String sql = (args != null && args.length > 0 && args[0] instanceof String s) ? s : null;
                return wrapPreparedStatement(cs, true, sql, dbSystem);
            }
            return result;
        }
    }

    private Statement wrapStatement(Statement delegate, String dbSystem) {
        return (Statement) Proxy.newProxyInstance(
                FlowTraceJdbcProxy.class.getClassLoader(),
                new Class<?>[]{Statement.class, FlowTraceJdbcProxy.class},
                new StatementInvocationHandler(delegate, dbSystem)
        );
    }

    private PreparedStatement wrapPreparedStatement(
            PreparedStatement delegate,
            boolean isCallable,
            String sql,
            String dbSystem) {
        Class<?>[] interfaces = isCallable
                ? new Class<?>[]{CallableStatement.class, FlowTraceJdbcProxy.class}
                : new Class<?>[]{PreparedStatement.class, FlowTraceJdbcProxy.class};
        return (PreparedStatement) Proxy.newProxyInstance(
                FlowTraceJdbcProxy.class.getClassLoader(),
                interfaces,
                new PreparedStatementInvocationHandler(delegate, sql, dbSystem)
        );
    }

    private final class StatementInvocationHandler implements InvocationHandler {
        private final Statement delegate;
        private final String dbSystem;
        private final List<String> batchSqls = new ArrayList<>();

        private StatementInvocationHandler(Statement delegate, String dbSystem) {
            this.delegate = delegate;
            this.dbSystem = dbSystem;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("equals".equals(name) && method.getParameterCount() == 1) {
                return proxy == args[0];
            }
            if ("hashCode".equals(name) && method.getParameterCount() == 0) {
                return System.identityHashCode(proxy);
            }
            if ("isWrapperFor".equals(name) && args != null && args.length == 1 && args[0] instanceof Class<?> iface) {
                return iface.isInstance(proxy) || delegate.isWrapperFor(iface);
            }
            if ("unwrap".equals(name) && args != null && args.length == 1 && args[0] instanceof Class<?> iface) {
                if (iface.isInstance(proxy)) {
                    return proxy;
                }
                return delegate.unwrap(iface);
            }

            if ("addBatch".equals(name) && args != null && args.length == 1 && args[0] instanceof String batchSql) {
                batchSqls.add(batchSql);
                return invokeDelegate(method, delegate, args);
            }
            if ("clearBatch".equals(name) && method.getParameterCount() == 0) {
                batchSqls.clear();
                return invokeDelegate(method, delegate, args);
            }

            boolean isBatchExec = ("executeBatch".equals(name) || "executeLargeBatch".equals(name))
                    && method.getParameterCount() == 0;
            boolean isDirectExec = STATEMENT_EXECUTION_METHODS.contains(name)
                    && args != null && args.length >= 1 && args[0] instanceof String;

            if (!isBatchExec && !isDirectExec) {
                return invokeDelegate(method, delegate, args);
            }

            String sql = isDirectExec
                    ? (String) args[0]
                    : (batchSqls.isEmpty() ? "BATCH" : String.join("; ", batchSqls));

            TraceContext.SpanContext parent = TraceContext.current();
            TraceContext.SpanContext child = TraceContext.startChild();
            long startMicros = FlowTraceClient.nowMicros();
            Throwable failure = null;
            try {
                return invokeDelegate(method, delegate, args);
            } catch (Throwable ex) {
                failure = ex;
                throw ex;
            } finally {
                long endMicros = FlowTraceClient.nowMicros();
                if (isBatchExec) {
                    batchSqls.clear();
                }
                emitDbSpan(dbSystem, sql, Map.of(), startMicros, endMicros, failure, child);
                if (parent != null) {
                    TraceContext.set(parent);
                } else {
                    TraceContext.clear();
                }
            }
        }
    }

    private final class PreparedStatementInvocationHandler implements InvocationHandler {
        private final PreparedStatement delegate;
        private final String sql;
        private final String dbSystem;
        private final Map<Integer, Object> bindParameters = new LinkedHashMap<>();

        private PreparedStatementInvocationHandler(PreparedStatement delegate, String sql, String dbSystem) {
            this.delegate = delegate;
            this.sql = sql;
            this.dbSystem = dbSystem;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("equals".equals(name) && method.getParameterCount() == 1) {
                return proxy == args[0];
            }
            if ("hashCode".equals(name) && method.getParameterCount() == 0) {
                return System.identityHashCode(proxy);
            }
            if ("isWrapperFor".equals(name) && args != null && args.length == 1 && args[0] instanceof Class<?> iface) {
                return iface.isInstance(proxy) || delegate.isWrapperFor(iface);
            }
            if ("unwrap".equals(name) && args != null && args.length == 1 && args[0] instanceof Class<?> iface) {
                if (iface.isInstance(proxy)) {
                    return proxy;
                }
                return delegate.unwrap(iface);
            }

            if ("clearParameters".equals(name) && method.getParameterCount() == 0) {
                bindParameters.clear();
                return invokeDelegate(method, delegate, args);
            }
            if (name.startsWith("set") && args != null && args.length >= 2 && args[0] instanceof Integer idx) {
                if ("setNull".equals(name)) {
                    bindParameters.put(idx, null);
                } else if (args[1] instanceof byte[]) {
                    bindParameters.put(idx, "[BYTES]");
                } else {
                    bindParameters.put(idx, args[1]);
                }
                return invokeDelegate(method, delegate, args);
            }

            boolean isExec = PREPARED_EXECUTION_METHODS.contains(name);
            if (!isExec) {
                return invokeDelegate(method, delegate, args);
            }

            String executedSql = (args != null && args.length >= 1 && args[0] instanceof String s) ? s : sql;
            Map<Integer, Object> paramSnapshot = new LinkedHashMap<>(bindParameters);

            TraceContext.SpanContext parent = TraceContext.current();
            TraceContext.SpanContext child = TraceContext.startChild();
            long startMicros = FlowTraceClient.nowMicros();
            Throwable failure = null;
            try {
                return invokeDelegate(method, delegate, args);
            } catch (Throwable ex) {
                failure = ex;
                throw ex;
            } finally {
                long endMicros = FlowTraceClient.nowMicros();
                emitDbSpan(dbSystem, executedSql, paramSnapshot, startMicros, endMicros, failure, child);
                if (parent != null) {
                    TraceContext.set(parent);
                } else {
                    TraceContext.clear();
                }
            }
        }
    }
}
