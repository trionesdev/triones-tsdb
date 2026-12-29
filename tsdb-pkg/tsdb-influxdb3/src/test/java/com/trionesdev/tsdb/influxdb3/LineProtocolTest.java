package com.trionesdev.tsdb.influxdb3;

import com.trionesdev.tsdb.api.model.Point;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class LineProtocolTest {
    private static final Instant TIME = Instant.ofEpochSecond(1, 23);

    private static Point.Builder point() {
        return Point.builder("Sensor").timestamp(TIME);
    }

    @Test
    void writesAllTypesWithLowerCaseNames() {
        assertEquals("sensor,device=d1 b=true,i=1i,l=9223372036854775807i,d=1.0E-7,s=\"x\" 1000000023",
                LineProtocol.line(point().tag("Device", "d1").field("B", true).field("i", 1)
                        .field("l", Long.MAX_VALUE).field("d", 1e-7).field("s", "x").build()));
    }

    @Test
    void writesExactValueOfFloats() {
        assertEquals("sensor v=0.10000000149011612 1000000023",
                LineProtocol.line(point().field("v", 0.1f).build()));
    }

    @Test
    void escapesSpecialCharacters() {
        assertEquals("sensor,t=a\\ b\\,c\\=d\\\\e\"' s=\"a b,c=d\\\\e\\\"\n'\" 1000000023",
                LineProtocol.line(point().tag("t", "a b,c=d\\e\"'").field("s", "a b,c=d\\e\"\n'").build()));
    }

    @Test
    void rejectsTagsThatCannotBeRepresented() {
        for (String value : new String[]{"a\nb", "a\tb", "a\\"}) {
            Point point = point().tag("t", value).field("v", 1).build();
            assertThrows(IllegalArgumentException.class, () -> LineProtocol.line(point));
        }
    }
}
