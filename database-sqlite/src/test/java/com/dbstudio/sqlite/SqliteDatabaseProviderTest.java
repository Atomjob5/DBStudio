package com.dbstudio.sqlite;

import com.dbstudio.spi.ConnectionField;
import com.dbstudio.spi.DatabaseCapability;
import com.dbstudio.spi.DatabaseProvider;
import com.dbstudio.spi.FieldType;
import com.dbstudio.spi.contract.DatabaseProviderContract;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteDatabaseProviderTest {
    @Test
    void satisfiesProviderDescriptorContract() {
        SqliteDatabaseProvider provider = new SqliteDatabaseProvider();
        DatabaseProviderContract.verifyDescriptor(provider);
        assertEquals("sqlite", provider.id());
        assertEquals("SQLite", provider.displayName());
        assertNull(provider.executionPlans());

        List<ConnectionField> fields = provider.connectionFields();
        assertEquals(2, fields.size());
        assertEquals("filePath", fields.get(0).key());
        assertEquals(FieldType.FILE, fields.get(0).type());
        assertTrue(fields.get(0).required());
        assertEquals("timeoutSeconds", fields.get(1).key());
        assertEquals(FieldType.INTEGER, fields.get(1).type());

        for (ConnectionField field : fields) {
            assertFalse(field.type() == FieldType.PASSWORD);
        }

        assertTrue(provider.capabilities().supports(DatabaseCapability.CATALOGS));
        assertTrue(provider.capabilities().supports(DatabaseCapability.TABLES));
        assertTrue(provider.capabilities().supports(DatabaseCapability.VIEWS));
        assertTrue(provider.capabilities().supports(DatabaseCapability.INDEXES));
        assertTrue(provider.capabilities().supports(DatabaseCapability.TRIGGERS));
        assertFalse(provider.capabilities().supports(DatabaseCapability.EXPLAIN_PLAN));
        assertFalse(provider.capabilities().supports(DatabaseCapability.EDITABLE_RESULTS));
    }

    @Test
    void isDiscoverableWithServiceLoader() {
        boolean found = false;
        for (DatabaseProvider provider : ServiceLoader.load(DatabaseProvider.class)) {
            if (provider.getClass() == SqliteDatabaseProvider.class) {
                found = true;
            }
        }
        assertTrue(found);
    }
}
