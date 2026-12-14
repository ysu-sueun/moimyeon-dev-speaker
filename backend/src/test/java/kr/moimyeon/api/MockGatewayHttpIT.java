package kr.moimyeon.api;

import java.net.ServerSocket;
import java.nio.file.*;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Real Java HTTP client <-> shipped Node mock server. Requires Node.js, not Docker. */
class MockGatewayHttpIT {
    static Process process;static MockGatewayClient gateway;static Path directory;
    @BeforeAll static void start()throws Exception{
        directory=Files.createTempDirectory("moimyeon-pg-http-");
        int port;try(var socket=new ServerSocket(0)){port=socket.getLocalPort();}
        var builder=new ProcessBuilder("node",Path.of("..","mock-pg","server.mjs").toString());
        builder.environment().put("PORT",Integer.toString(port));builder.environment().put("MOCK_PG_FILE",directory.resolve("data.json").toString());
        builder.environment().put("MOCK_PG_TOKEN","test-token");
        process=builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        gateway=new MockGatewayClient("http://127.0.0.1:"+port,"test-token");
        boolean ready=false;for(int n=0;n<100;n++){
            if(!process.isAlive())throw new AssertionError("Mock PG exited before startup, exit code="+process.exitValue());
            try{gateway.lookup(UUID.randomUUID().toString());ready=true;break;}catch(Exception ignored){Thread.sleep(50);}
        }
        assertTrue(ready,"Mock PG did not start");
    }
    @AfterAll static void stop()throws Exception{
        stopProcess(process);
        deleteDirectory(directory);
    }
    static void stopProcess(Process child)throws Exception{
        if(child==null)return;
        child.destroy();
        if(!child.waitFor(3,java.util.concurrent.TimeUnit.SECONDS)){
            child.destroyForcibly();
            // destroyForcibly requests termination; it does not wait for native handles to close.
            if(!child.waitFor(5,java.util.concurrent.TimeUnit.SECONDS))
                throw new IllegalStateException("Test-owned Node process did not exit: "+child.pid());
        }
        child.getInputStream().close();child.getErrorStream().close();child.getOutputStream().close();
    }
    static void deleteDirectory(Path root)throws Exception{
        if(root==null||!Files.exists(root))return;
        java.util.List<Path> paths;
        // Close the walk before deleting directories (Windows directory handles matter).
        try(var files=Files.walk(root)){paths=files.sorted(java.util.Comparator.reverseOrder()).toList();}
        for(var path:paths){
            for(int attempt=0;;attempt++){
                try{Files.deleteIfExists(path);break;}
                catch(FileSystemException locked){if(attempt>=9)throw locked;Thread.sleep(100);}
            }
        }
    }
    @Test void approveLookupReplayAndRefund()throws Exception{
        String id=UUID.randomUUID().toString();assertNull(gateway.lookup(id));
        assertEquals("PAID",gateway.charge(id,50000,"APPROVE").state());
        assertEquals("PAID",gateway.charge(id,50000,"APPROVE").state());
        assertEquals(50000,gateway.lookup(id).amount());
        assertEquals("REFUNDED",gateway.refund(id,50000).state());
        assertEquals("REFUNDED",gateway.refund(id,50000).state());
    }
    @Test void realTimeoutAfterApprovalRecoveredByQuery()throws Exception{
        String id=UUID.randomUUID().toString();
        assertTimeout(Duration.ofSeconds(4),()->assertThrows(java.net.http.HttpTimeoutException.class,()->gateway.charge(id,100,"TIMEOUT_AFTER_APPROVAL")));
        assertEquals("PAID",gateway.lookup(id).state());
        assertEquals("PAID",gateway.charge(id,100,"TIMEOUT_AFTER_APPROVAL").state());
    }
    @Test void realRefundTimeoutRecoveredByQuery()throws Exception{
        String id=UUID.randomUUID().toString();gateway.charge(id,100,"REFUND_TIMEOUT");
        assertThrows(java.net.http.HttpTimeoutException.class,()->gateway.refund(id,100));
        assertEquals("REFUNDED",gateway.lookup(id).state());
    }
    @Test void incompatibleReplayFails()throws Exception{
        String id=UUID.randomUUID().toString();gateway.charge(id,1,"APPROVE");
        assertThrows(IllegalStateException.class,()->gateway.charge(id,2,"APPROVE"));
    }
    @Test void clientRefusesNetworkInsideTransaction(){
        var ds=new org.h2.jdbcx.JdbcDataSource();ds.setURL("jdbc:h2:mem:clientguard");
        new TransactionTemplate(new DataSourceTransactionManager(ds)).executeWithoutResult(s->
            assertThrows(IllegalStateException.class,()->gateway.lookup(UUID.randomUUID().toString())));
    }
    @Test void cleanupWaitsForTerminationBeforeDeletingAnOpenFile()throws Exception{
        Path root=Files.createTempDirectory("moimyeon-pg-cleanup-");
        Path held=root.resolve("held.log");
        // On Unix ignore graceful termination so the forced-stop branch is exercised.
        String script="process.on('SIGTERM',()=>{});const fs=require('node:fs');const fd=fs.openSync(process.argv[1],'w');setInterval(()=>{},1000);";
        Process child=null;
        try{
            child=new ProcessBuilder("node","-e",script,held.toString()).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            for(int n=0;n<100&&!Files.exists(held);n++)Thread.sleep(20);
            assertTrue(Files.exists(held),"child did not create the held file");
            stopProcess(child);
            assertFalse(child.isAlive());
            deleteDirectory(root);assertFalse(Files.exists(root));
        }finally{
            if(child!=null&&child.isAlive())stopProcess(child);
            deleteDirectory(root);
        }
    }

}
