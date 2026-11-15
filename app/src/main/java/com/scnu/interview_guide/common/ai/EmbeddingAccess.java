package com.scnu.interview_guide.common.ai;

import org.springframework.stereotype.Component;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/** 向量任务/查询共用读锁，切换模型时等待当前批次整体结束，避免跨模型写入。 */
@Component
public class EmbeddingAccess {
    private final ReentrantReadWriteLock lock=new ReentrantReadWriteLock(true);
    public <T> T read(Supplier<T> action) { lock.readLock().lock();try{return action.get();}finally{lock.readLock().unlock();} }
    public <T> T write(Supplier<T> action) { lock.writeLock().lock();try{return action.get();}finally{lock.writeLock().unlock();} }
}
