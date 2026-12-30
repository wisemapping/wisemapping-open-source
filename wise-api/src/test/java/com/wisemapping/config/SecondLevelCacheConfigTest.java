package com.wisemapping.config;

import org.hibernate.cache.jcache.ConfigSettings;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

import javax.cache.CacheManager;
import javax.cache.Caching;
import javax.cache.spi.CachingProvider;
import java.net.URI;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The tests run without the second-level cache (application-test.yml), so this checks its
 * configuration on its own: that Hibernate is pointed at ehcache.xml under the names it reads,
 * and that ehcache.xml is valid and declares every region Hibernate opens. Under
 * hibernate.jakarta.cache.* Hibernate ignored the file, which was invalid too, and production
 * ran on caches with no limits and no expiry.
 */
class SecondLevelCacheConfigTest {

    private static final String PREFIX = "spring.jpa.properties.";

    @Test
    void hibernateIsPointedAtEhcacheXmlUnderTheNamesItReads() {
        final YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        final Properties properties = yaml.getObject();
        assertNotNull(properties);

        assertEquals("classpath:ehcache.xml", properties.getProperty(PREFIX + ConfigSettings.CONFIG_URI));
        assertEquals("org.ehcache.jsr107.EhcacheCachingProvider", properties.getProperty(PREFIX + ConfigSettings.PROVIDER));
    }

    @Test
    void ehcacheXmlDeclaresEveryRegionHibernateOpens() throws Exception {
        final CachingProvider provider = Caching.getCachingProvider("org.ehcache.jsr107.EhcacheCachingProvider");
        final URI uri = new ClassPathResource("ehcache.xml").getURL().toURI();
        try (CacheManager manager = provider.getCacheManager(uri, getClass().getClassLoader())) {
            for (String region : new String[]{
                    "com.wisemapping.model.Collaborator",
                    "default-query-results-region",
                    "default-update-timestamps-region"}) {
                assertNotNull(manager.getCache(region), region + " is not declared in ehcache.xml");
            }
        }
    }
}
