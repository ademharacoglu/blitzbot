package dev.adem.autobuilder.test;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import java.util.concurrent.TimeUnit;
import net.minecraft.network.Connection;

/** Holds back everything the server sends, to play like on a far away server. */
final class Lag {
	private Lag() {}

	static void add(Connection connection, int millis) {
		try {
			for (var f : Connection.class.getDeclaredFields()) {
				if (f.getType() != Channel.class) continue;
				f.setAccessible(true);
				((Channel) f.get(connection)).pipeline().addBefore("packet_handler", "autobuilder_lag", new ChannelInboundHandlerAdapter() {
					@Override
					public void channelRead(ChannelHandlerContext ctx, Object msg) {
						ctx.executor().schedule(() -> ctx.fireChannelRead(msg), millis, TimeUnit.MILLISECONDS);
					}
				});
			}
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}
}
