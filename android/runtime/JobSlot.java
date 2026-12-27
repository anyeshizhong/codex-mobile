package local.suixing.codex;

import java.io.IOException;
import java.util.concurrent.*;

/** Shared process queue: at most one active job and two FIFO waiters.
 * Only queued work can be removed here. Running jobs use PhoneRuntime.Active. */
final class JobSlot {
    private static final ThreadPoolExecutor pool=new ThreadPoolExecutor(
        1,1,15,TimeUnit.SECONDS,new ArrayBlockingQueue<Runnable>(2),
        task->{Thread worker=new Thread(task,"sx-work");worker.setDaemon(true);return worker;});
    static {pool.allowCoreThreadTimeOut(true);}
    static final class Work implements Runnable {
        final Object owner;
        final Runnable task;
        Work(Object owner,Runnable task){this.owner=owner;this.task=task;}
        public void run(){task.run();}
    }
    static boolean offer(Object owner,Runnable task){
        try{pool.execute(new Work(owner,task));return true;}
        catch(RejectedExecutionException full){return false;}
    }
    static void cancel(Object owner){
        for(Runnable r:pool.getQueue())if(r instanceof Work&&((Work)r).owner==owner)pool.remove(r);
    }
    static <T> T check(Callable<T> task)throws Exception{
        FutureTask<T> future=new FutureTask<>(task);
        if(!offer(future,future))throw new IOException("手机计算繁忙，请稍后重试");
        try{return future.get(55,TimeUnit.SECONDS);}
        catch(ExecutionException e){
            if(e.getCause() instanceof Exception)throw (Exception)e.getCause();
            throw new IOException("运行时检查失败",e);
        }finally{cancel(future);future.cancel(true);}
    }
}