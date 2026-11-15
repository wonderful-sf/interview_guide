package com.scnu.interview_guide.common.annotation;

import java.lang.annotation.*;
import java.util.concurrent.TimeUnit;

/** 方法限流；同一方法的所有规则必须同时通过，默认每秒 count 次。 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Repeatable(RateLimit.Container.class)
public @interface RateLimit {
    Dimension dimension() default Dimension.GLOBAL;
    int count();
    long interval() default 1;
    TimeUnit timeUnit() default TimeUnit.SECONDS;

    enum Dimension { GLOBAL, IP }

    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    @interface Container { RateLimit[] value(); }
}
