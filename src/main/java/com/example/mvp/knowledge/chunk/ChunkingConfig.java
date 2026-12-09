package com.example.mvp.knowledge.chunk;

import com.example.mvp.knowledge.block.CodeBlock;
import com.example.mvp.knowledge.block.HeadingBlock;
import com.example.mvp.knowledge.block.HtmlTableBlock;
import com.example.mvp.knowledge.block.ImageBlock;
import com.example.mvp.knowledge.block.ListBlock;
import com.example.mvp.knowledge.block.ParagraphBlock;
import com.example.mvp.knowledge.block.TableBlock;
import com.example.mvp.knowledge.chunk.blockaware.BlockAwareChunkerDispatcher;
import com.example.mvp.knowledge.chunk.blockaware.BlockChunker;
import com.example.mvp.knowledge.chunk.blockaware.ChunkPacker;
import com.example.mvp.knowledge.chunk.blockaware.CodeChunker;
import com.example.mvp.knowledge.chunk.blockaware.HeadingChunker;
import com.example.mvp.knowledge.chunk.blockaware.HeadingHandler;
import com.example.mvp.knowledge.chunk.blockaware.HtmlTableChunker;
import com.example.mvp.knowledge.chunk.blockaware.ImageChunker;
import com.example.mvp.knowledge.chunk.blockaware.ListChunker;
import com.example.mvp.knowledge.chunk.blockaware.ParagraphChunker;
import com.example.mvp.knowledge.chunk.blockaware.TableChunker;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * ★ 站 30：<b>分块内核的装配</b>。
 *
 * <p>★ 刻意<b>不给这些类加 {@code @Component}</b>，而是在这里显式注册：
 * 组件扫描 + 显式注册两份 ⇒ 注入歧义。解析层（站 30 的 parser 包）同理。</p>
 *
 * <p>★ 整层挂在 {@code mvp.knowledge.enabled} 下（与知识管理面同开同关）：
 * 这一层只服务知识入库，不需要时不该被装配。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "mvp.knowledge.enabled", havingValue = "true")
@EnableConfigurationProperties(ChunkerProperties.class)
public class ChunkingConfig {

    @Bean
    public HeadingHandler headingHandler() {
        return new HeadingHandler();
    }

    @Bean
    public ChunkPacker chunkPacker() {
        return new ChunkPacker();
    }

    @Bean
    public BlockChunker<HeadingBlock> headingChunker() {
        return new HeadingChunker();
    }

    @Bean
    public BlockChunker<ParagraphBlock> paragraphChunker() {
        return new ParagraphChunker();
    }

    @Bean
    public BlockChunker<ListBlock> listChunker() {
        return new ListChunker();
    }

    @Bean
    public BlockChunker<TableBlock> tableChunker() {
        return new TableChunker();
    }

    @Bean
    public BlockChunker<HtmlTableBlock> htmlTableChunker() {
        return new HtmlTableChunker();
    }

    @Bean
    public BlockChunker<ImageBlock> imageChunker() {
        return new ImageChunker();
    }

    @Bean
    public BlockChunker<CodeBlock> codeChunker() {
        return new CodeChunker();
    }

    @Bean
    public BlockAwareChunkerDispatcher blockAwareChunkerDispatcher(HeadingHandler headingHandler,
                                                                   ChunkPacker chunkPacker,
                                                                   List<BlockChunker<?>> chunkers) {
        return new BlockAwareChunkerDispatcher(headingHandler, chunkPacker, chunkers);
    }

    @Bean
    public ChunkingService chunkingService(BlockAwareChunkerDispatcher dispatcher) {
        return new ChunkingService(dispatcher);
    }
}
