package com.dbstudio.server;

import static org.junit.jupiter.api.Assertions.*;
import com.dbstudio.desktop.persistence.WorkspaceRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.server.LocalServerPort;
import org.springframework.http.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dbstudio.open-browser=false","dbstudio.local-access-token.enabled=true",
        "dbstudio.data-directory=${java.io.tmpdir}/dbstudio-file-api-${random.uuid}"
})
class FileWorkspaceApiTest {
    @LocalServerPort int port;
    @Autowired TestRestTemplate http;
    @Autowired LocalAccessToken token;
    @Autowired WorkspaceRegistry registry;
    @Autowired WorkspaceRepository repository;
    @Autowired ObjectMapper mapper;
    @TempDir Path temporary;
    @Test @SuppressWarnings("unchecked") void authenticatesScopesAndPersistsFileReferences() throws Exception {
        String client=UUID.randomUUID().toString();
        String workspace=registry.createCatalog("files").id(); registry.open(workspace,client,false);
        String base="http://127.0.0.1:"+port+"/api/v1/workspaces/"+workspace;
        java.net.HttpURLConnection unauthorized=(java.net.HttpURLConnection)new java.net.URL(base+"/files/roots").openConnection();
        unauthorized.setRequestMethod("POST");
        try { assertEquals(401,unauthorized.getResponseCode()); } finally { unauthorized.disconnect(); }
        ResponseEntity<String> exchange=http.postForEntity("http://127.0.0.1:"+port+"/api/v1/auth/exchange",Collections.singletonMap("token",token.launchValue()),String.class);
        String cookie=exchange.getHeaders().getFirst(HttpHeaders.SET_COOKIE); assertNotNull(cookie);
        HttpHeaders headers=new HttpHeaders(); headers.setContentType(MediaType.APPLICATION_JSON);
        headers.add(HttpHeaders.COOKIE,cookie.substring(0,cookie.indexOf(';'))); headers.add("X-DBStudio-Client-Id",client);
        headers.add(HttpHeaders.ORIGIN,"http://127.0.0.1:"+port);
        Map<String,Object> configured=http.postForEntity(base+"/files/configure",new HttpEntity<Map<String,Object>>(ApiPayloads.map("name","scripts","directory",temporary.toRealPath().toString(),"extensions",""),headers),Map.class).getBody();
        assertNotNull(configured); String root=String.valueOf(configured.get("id")); assertNotEquals("null",root);
        ResponseEntity<Map> created=http.postForEntity(base+"/files/create",new HttpEntity<Map<String,Object>>(ApiPayloads.map("rootId",root,"parent","","name","test.sql"),headers),Map.class);
        assertEquals(HttpStatus.OK,created.getStatusCode());
        ResponseEntity<List> listing=http.postForEntity(base+"/files/list",new HttpEntity<Map<String,Object>>(ApiPayloads.map("rootId",root,"path","","directoriesOnly",false),headers),List.class);
        Map<String,Object> entry=(Map<String,Object>)listing.getBody().get(0);
        assertTrue(entry.get("modifiedAt") instanceof Number);
        assertTrue(entry.get("createdAt")==null || entry.get("createdAt") instanceof Number);
        Map<String,Object> ref=(Map<String,Object>)created.getBody().get("reference"); assertNotNull(ref);
        String editor=registry.requireOwned(workspace,client).editors().create().id().toString();
        ResponseEntity<Map> draft=http.exchange(base+"/editors/"+editor+"/draft",HttpMethod.PUT,new HttpEntity<Map<String,Object>>(ApiPayloads.map("title","test.sql","sqlText","select 1","fileName","test.sql","filePath",ref.get("identity"),"fileReference",mapper.writeValueAsString(ref),"dirty",false),headers),Map.class);
        assertEquals(HttpStatus.OK,draft.getStatusCode());
        assertNotNull(repository.checkpoints(workspace).get(0).fileReference());
        HttpHeaders other=new HttpHeaders(); other.putAll(headers); other.set("X-DBStudio-Client-Id","wrong-client");
        assertEquals(HttpStatus.CONFLICT,http.postForEntity(base+"/files/roots",new HttpEntity<Map<String,Object>>(Collections.emptyMap(),other),Map.class).getStatusCode());
        ResponseEntity<Map> traversal=http.postForEntity(base+"/files/read",new HttpEntity<Map<String,Object>>(ApiPayloads.map("rootId",root,"path","../outside"),headers),Map.class);
        assertEquals("INVALID_PATH",traversal.getBody().get("code"));
    }
    @Test @SuppressWarnings("unchecked") void headlessDirectoryBrowsingIsReadOnlyAndRequiresWorkspaceOwnership() throws Exception {
        String client=UUID.randomUUID().toString(),workspace=registry.createCatalog("browser").id(); registry.open(workspace,client,false);
        String base="http://127.0.0.1:"+port+"/api/v1/workspaces/"+workspace+"/files/";
        ResponseEntity<String> exchange=http.postForEntity("http://127.0.0.1:"+port+"/api/v1/auth/exchange",Collections.singletonMap("token",token.launchValue()),String.class);
        String cookie=exchange.getHeaders().getFirst(HttpHeaders.SET_COOKIE); assertNotNull(cookie);
        HttpHeaders headers=new HttpHeaders(); headers.setContentType(MediaType.APPLICATION_JSON);
        headers.add(HttpHeaders.COOKIE,cookie.substring(0,cookie.indexOf(';'))); headers.add("X-DBStudio-Client-Id",client);
        Path directory=temporary.toRealPath(); Files.createDirectory(directory.resolve("child")); Files.write(directory.resolve("not-a-directory.sql"),new byte[0]);
        Map<String,Object> roots=http.postForEntity(base+"directoryRoots",new HttpEntity<Map<String,Object>>(Collections.emptyMap(),headers),Map.class).getBody();
        assertTrue(roots.get("locations") instanceof List);
        Map<String,Object> listing=http.postForEntity(base+"browseDirectories",new HttpEntity<Map<String,Object>>(ApiPayloads.map("path",directory.toString()),headers),Map.class).getBody();
        assertEquals(directory.toString(),listing.get("path"));
        List<Map<String,Object>> entries=(List<Map<String,Object>>)listing.get("entries");
        assertEquals(1,entries.size()); assertEquals("child",entries.get(0).get("name"));
        List<?> configured=http.postForEntity(base+"roots",new HttpEntity<Map<String,Object>>(Collections.emptyMap(),headers),List.class).getBody();
        assertTrue(configured.isEmpty(),"Browsing must not register a file workspace");
        Map<String,Object> file=http.postForEntity(base+"read",new HttpEntity<Map<String,Object>>(ApiPayloads.map("rootId","unregistered","path","not-a-directory.sql"),headers),Map.class).getBody();
        assertEquals("ROOT_NOT_FOUND",file.get("code"));
        HttpHeaders other=new HttpHeaders(); other.putAll(headers); other.set("X-DBStudio-Client-Id","other-client");
        assertEquals(HttpStatus.CONFLICT,http.postForEntity(base+"browseDirectories",new HttpEntity<Map<String,Object>>(ApiPayloads.map("path",directory.toString()),other),Map.class).getStatusCode());
        Map<String,Object> rootConfig=http.postForEntity(base+"configure",new HttpEntity<Map<String,Object>>(ApiPayloads.map("name","颜色目录","directory",directory.toString(),"color","#ABCDEF"),headers),Map.class).getBody();
        String rootId=String.valueOf(rootConfig.get("id")); assertEquals("#abcdef",rootConfig.get("color"));
        Map<String,Object> appearance=ApiPayloads.map("rootId",rootId,"path","child","color","#123456");
        http.postForEntity(base+"setFolderColor",new HttpEntity<Map<String,Object>>(appearance,headers),Map.class);
        List<?> colors=http.postForEntity(base+"folderColors",new HttpEntity<Map<String,Object>>(Collections.emptyMap(),headers),List.class).getBody();
        assertEquals(1,colors.size());
        assertEquals(HttpStatus.CONFLICT,http.postForEntity(base+"setFolderColor",new HttpEntity<Map<String,Object>>(appearance,other),Map.class).getStatusCode());
        assertEquals(HttpStatus.CONFLICT,http.postForEntity(base+"folderColors",new HttpEntity<Map<String,Object>>(Collections.emptyMap(),other),Map.class).getStatusCode());
        Map<String,Object> retired=http.postForEntity(base+"pickDirectory",new HttpEntity<Map<String,Object>>(Collections.emptyMap(),headers),Map.class).getBody();
        assertEquals("UNKNOWN_FILE_OPERATION",retired.get("code"));
    }
}
