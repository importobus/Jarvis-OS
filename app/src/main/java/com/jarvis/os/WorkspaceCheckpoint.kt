package com.jarvis.os

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class WorkspaceSnapshot(val first:String,val second:String,val split:Boolean,val savedAt:Long)

/** Versioned, bounded and authenticated blob. No plaintext fallback. */
internal object WorkspaceCheckpointCodec {
    private val aad="JARVIS_WORKSPACE_R12_V1".toByteArray(Charsets.UTF_8)
    const val MAX_FILE=100_000
    fun encode(value:WorkspaceSnapshot,key:SecretKey):ByteArray {
        require(value.first.length<=WorkspacePolicy.LIMIT && value.second.length<=WorkspacePolicy.LIMIT && value.savedAt>0)
        val plain=ByteArrayOutputStream().also{b->DataOutputStream(b).use{d->
            d.writeInt(1);d.writeLong(value.savedAt);d.writeBoolean(value.split)
            for(s in listOf(value.first,value.second)){val bytes=s.toByteArray(Charsets.UTF_8);d.writeInt(bytes.size);d.write(bytes)}
        }}.toByteArray()
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key);cipher.updateAAD(aad)
        val iv=cipher.iv;require(iv.size==12)
        return iv+cipher.doFinal(plain)
    }
    fun decode(blob:ByteArray,key:SecretKey):WorkspaceSnapshot {
        require(blob.size in 29..MAX_FILE)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,blob.copyOfRange(0,12)));cipher.updateAAD(aad)
        val plain=cipher.doFinal(blob,12,blob.size-12)
        return DataInputStream(ByteArrayInputStream(plain)).use{d->
            require(d.readInt()==1);val time=d.readLong();require(time>0);val split=d.readBoolean()
            fun read():String {
                val size=d.readInt();require(size in 0..WorkspacePolicy.LIMIT*4 && size<=d.available())
                return ByteArray(size).also{d.readFully(it)}.toString(Charsets.UTF_8).also{require(it.length<=WorkspacePolicy.LIMIT)}
            }
            val a=read();val b=read();require(d.available()==0)
            WorkspaceSnapshot(a,b,split,time)
        }
    }
}

/** User explicitly saves/restores one checkpoint, outside cloud backups. */
internal object WorkspaceCheckpoint {
    private const val ALIAS="jarvis_workspace_checkpoint_v1"
    private fun file(c:Context)=AtomicFile(File(c.noBackupFilesDir,"workspace_checkpoint_v1.bin"))
    private fun key(create:Boolean):SecretKey{
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (ks.getKey(ALIAS,null) as? SecretKey)?.let{return it}
        check(create && !ks.containsAlias(ALIAS)){"Checkpoint key unavailable"}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    @Synchronized fun save(c:Context,value:WorkspaceSnapshot){
        val data=WorkspaceCheckpointCodec.encode(value,key(true))
        val f=file(c);val stream=f.startWrite()
        try{stream.write(data);f.finishWrite(stream)}catch(e:Exception){f.failWrite(stream);throw e}
    }
    @Synchronized fun restore(c:Context):WorkspaceSnapshot?{
        val f=file(c);if(!f.baseFile.exists() && !File(f.baseFile.path+".bak").exists())return null
        val data=f.openRead().use{input->
            val out=ByteArrayOutputStream();val buffer=ByteArray(4096)
            while(true){val n=input.read(buffer);if(n<0)break;require(out.size()+n<=WorkspaceCheckpointCodec.MAX_FILE);out.write(buffer,0,n)}
            out.toByteArray()
        }
        return WorkspaceCheckpointCodec.decode(data,key(false))
    }
    @Synchronized fun clear(c:Context){val f=file(c);f.delete();check(!f.baseFile.exists() && !File(f.baseFile.path+".bak").exists())}
}
