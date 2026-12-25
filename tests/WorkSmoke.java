package local.suixing.codex;

import java.util.*;
import java.util.concurrent.*;

public class WorkSmoke {
    static void require(boolean value){if(!value)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        CountDownLatch start=new CountDownLatch(1),end=new CountDownLatch(1),done=new CountDownLatch(2);
        List<Integer> order=Collections.synchronizedList(new ArrayList<>());
        Object closed=new Object();
        require(JobSlot.offer("first",()->{
            start.countDown();
            try{end.await(3,TimeUnit.SECONDS);}catch(InterruptedException e){throw new AssertionError();}
            order.add(1);
        }));
        require(start.await(2,TimeUnit.SECONDS));
        require(JobSlot.offer(closed,()->order.add(99)));
        require(JobSlot.offer("next",()->{order.add(2);done.countDown();}));
        require(!JobSlot.offer("too many",()->order.add(100)));
        JobSlot.cancel(closed);
        require(JobSlot.offer("last",()->{order.add(3);done.countDown();}));
        end.countDown();
        require(done.await(3,TimeUnit.SECONDS));
        require(order.equals(Arrays.asList(1,2,3)));
        require(JobSlot.check(()->42)==42);
        System.out.println("Single worker, FIFO, bounded admission, cancellation and reuse OK");
    }
}