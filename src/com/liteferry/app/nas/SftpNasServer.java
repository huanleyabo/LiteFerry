package com.liteferry.app.nas;

import com.liteferry.app.R;

import android.content.Context;
import android.os.Build;

import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.mina.MinaServiceFactoryFactory;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Collections;

public class SftpNasServer {

    private final Context appContext;
    private final int port;
    private final File rootDir;
    private final boolean authEnabled;
    private final String username;
    private final String password;

    private SshServer sshd;

    public SftpNasServer(Context ctx, int port, File rootDir, boolean authEnabled, String username, String password) {
        this.appContext = ctx.getApplicationContext();
        this.port = port;
        this.rootDir = rootDir;
        this.authEnabled = authEnabled;
        this.username = username != null ? username : "admin";
        this.password = password != null ? password : "";
    }

    private KeyPair loadOrCreateHostKey() throws Exception {
        File keyFile = new File(appContext.getFilesDir(), "sftp_host_rsa.ser");
        if (keyFile.exists()) {
            try (ObjectInputStream ois = new ObjectInputStream(new FileInputStream(keyFile))) {
                Object obj = ois.readObject();
                if (obj instanceof KeyPair) return (KeyPair) obj;
            } catch (Throwable ignored) {
            }
        }
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        try (ObjectOutputStream oos = new ObjectOutputStream(new FileOutputStream(keyFile))) {
            oos.writeObject(kp);
        } catch (Throwable ignored) {
        }
        return kp;
    }

    public void start() throws Exception {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            throw new UnsupportedOperationException("SFTP 需要 Android 8.0 及以上系统");
        }
        if (!rootDir.exists()) rootDir.mkdirs();

        System.setProperty("user.home", rootDir.getAbsolutePath());
        sshd = SshServer.setUpDefaultServer();
        sshd.setIoServiceFactoryFactory(new MinaServiceFactoryFactory());
        sshd.setPort(port);

        KeyPair hostKey = loadOrCreateHostKey();
        sshd.setKeyPairProvider(KeyPairProvider.wrap(hostKey));

        sshd.setPasswordAuthenticator((u, p, session) -> {
            if (!authEnabled) return true;
            return username.equals(u) && password.equals(p);
        });

        sshd.setSubsystemFactories(Collections.singletonList(new SftpSubsystemFactory.Builder().build()));
        sshd.setFileSystemFactory(new VirtualFileSystemFactory(rootDir.toPath()));
        sshd.start();
        NasService.addLog("SFTP 服务已启动，端口: " + port + (authEnabled ? " (账号密码验证)" : " (任意账号密码可登)"));
    }

    public void stop() {
        if (sshd != null) {
            try {
                sshd.stop(true);
            } catch (Throwable ignored) {
            }
            sshd = null;
        }
        NasService.addLog("SFTP 服务已停止");
    }
}
