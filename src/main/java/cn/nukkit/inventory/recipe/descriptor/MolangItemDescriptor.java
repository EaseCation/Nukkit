package cn.nukkit.inventory.recipe.descriptor;

import cn.nukkit.item.Item;
import cn.nukkit.molang.MolangCompileOptions;
import cn.nukkit.molang.MolangExpression;
import cn.nukkit.molang.MolangVersion;
import cn.nukkit.molang.compiler.MolangCompileException;
import cn.nukkit.molang.compiler.MolangCompiler;
import cn.nukkit.molang.lexer.Lexer;
import cn.nukkit.molang.lexer.Token;
import cn.nukkit.molang.lexer.TokenType;
import cn.nukkit.molang.parser.Parser;
import cn.nukkit.molang.parser.ast.Stmt;
import cn.nukkit.molang.runtime.MolangQueryDefinition;
import cn.nukkit.molang.runtime.MolangQuerySchema;
import cn.nukkit.molang.runtime.MolangRuntime;
import cn.nukkit.molang.runtime.MolangRuntimeTemplate;
import cn.nukkit.network.protocol.types.ItemDescriptorType;
import lombok.ToString;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Set;

@ToString
public class MolangItemDescriptor implements ItemDescriptor {
    private static final MolangExpression NEVER_MATCH = _ -> 0;
    private static final MolangRuntimeTemplate ITEM_CONTEXT = MolangRuntime.builder()
            .strictQueries(true)
            .queryNumber(tagQuery("any_tag"), (runtime, tags) -> matchesTags((Item) runtime.getHost(), tags, false))
            .queryNumber(tagQuery("all_tags"), (runtime, tags) -> matchesTags((Item) runtime.getHost(), tags, true))
            .template();
    private static final MolangQuerySchema TAG_QUERIES = ITEM_CONTEXT.newRuntime().querySchema();

    private final String expression;
    private final int version;

    @ToString.Exclude
    @Nullable
    private transient volatile MolangExpression compiled;

    public MolangItemDescriptor(String expression, int version) {
        this(expression, version, compile(expression, version));
    }

    private MolangItemDescriptor(String expression, int version, @Nullable MolangExpression compiled) {
        this.expression = expression;
        this.version = version;
        this.compiled = compiled;
    }

    /**
     * 网络解码时保留原文与版本,到实际匹配时才编译.
     */
    public static MolangItemDescriptor fromNetwork(String expression, int version) {
        return new MolangItemDescriptor(expression, version, null);
    }

    @Override
    public ItemDescriptorType getType() {
        return ItemDescriptorType.MOLANG;
    }

    @Override
    public boolean accepts(Item item) {
        if (item.isNull()) {
            return false;
        }
        MolangExpression program = compiled;
        if (program == null) {
            program = compileIfAbsent();
        }
        if (program == NEVER_MATCH) {
            return false;
        }
        float result = program.evaluate(ITEM_CONTEXT.newRuntime(item));
        return Float.isFinite(result) && result != 0;
    }

    public String getExpression() {
        return expression;
    }

    public int getVersion() {
        return version;
    }

    private static float matchesTags(Item item, Object[] tags, boolean all) {
        if (tags.length == 0) {
            return 0;
        }
        for (Object tag : tags) {
            boolean present = tag instanceof String name && item.hasItemTag(name);
            if (present != all) {
                return all ? 0 : 1;
            }
        }
        return all ? 1 : 0;
    }

    private static MolangExpression compile(String source, int version) {
        MolangVersion[] versions = MolangVersion.getValues();
        if (version < 0 || version >= versions.length) {
            throw new IllegalArgumentException("Unsupported item descriptor Molang version: " + version);
        }
        MolangVersion language = versions[version];
        if (source == null) {
            throw new MolangCompileException("Missing item descriptor Molang expression");
        }
        List<Token> tokens = new Lexer(source).tokenize();
        // 物品描述符仅允许标签查询,连未执行分支中的查询也在编译优化前检查
        for (Token token : tokens) {
            if (token.type() == TokenType.QUERY && TAG_QUERIES.get(token.value()) == null) {
                throw new MolangCompileException("Unsupported item descriptor query: query." + token.value());
            }
        }
        Stmt.Program program = new Parser(tokens, language).parse();
        if (program.statements().isEmpty()) {
            throw new MolangCompileException("Empty item descriptor Molang expression");
        }
        return new MolangCompiler(program, new MolangCompileOptions(language, TAG_QUERIES, true)).compile();
    }

    private synchronized MolangExpression compileIfAbsent() {
        if (compiled == null) {
            try {
                compiled = compile(expression, version);
            } catch (MolangCompileException | IllegalArgumentException invalidDescriptor) {
                // 未知版本或无效表达式仍可原样传输,但不能作为有效的配方原料
                compiled = NEVER_MATCH;
            }
        }
        return compiled;
    }

    private static MolangQueryDefinition tagQuery(String name) {
        return new MolangQueryDefinition(
                name,
                MolangQueryDefinition.ValueType.NUMBER,
                0,
                Integer.MAX_VALUE,
                MolangQueryDefinition.Effect.READ_ONLY,
                MolangQueryDefinition.Stability.NONE,
                Set.of("host.item_tags"),
                Set.of(),
                List.of(),
                false);
    }
}
