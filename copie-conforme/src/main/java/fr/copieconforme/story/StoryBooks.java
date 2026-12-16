package fr.copieconforme.story;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;

import java.util.ArrayList;
import java.util.List;

/** Les écrits du Disparu : la note déchirée (donnée à chaque joueur) et son journal (sur le lutrin de la cabane). */
public final class StoryBooks {
    public static final String AUTHOR = "Leo";
    private static final int JOURNAL_PAGES = 9;

    private StoryBooks() {
    }

    /** La note : les coordonnées de la cabane, et un avertissement. Le bas est arraché. */
    public static ItemStack note(BlockPos cabin) {
        BlockPos c = Places.cabinCenter(cabin);
        List<Filterable<Component>> pages = List.of(Filterable.passThrough(
                Component.translatable("copieconforme.book.note.page", String.valueOf(c.getX()), String.valueOf(c.getZ()))));
        // Génération 3 = « en lambeaux » dans l'infobulle.
        return book("Note", 3, pages, "copieconforme.book.note.title");
    }

    /** Le journal : ce que Leo a compris de l'Imitateur, et où sont les deux autres Empreintes. */
    public static ItemStack journal(BlockPos village, BlockPos mine) {
        List<Filterable<Component>> pages = new ArrayList<>();
        for (int i = 1; i <= JOURNAL_PAGES; i++) {
            Component page = switch (i) {
                case 7 -> Component.translatable("copieconforme.book.journal.7", String.valueOf(village.getX()), String.valueOf(village.getZ()));
                case 8 -> Component.translatable("copieconforme.book.journal.8", String.valueOf(mine.getX()), String.valueOf(mine.getZ()));
                case 9 -> Component.translatable("copieconforme.book.journal.9").withStyle(ChatFormatting.DARK_RED);
                default -> Component.translatable("copieconforme.book.journal." + i);
            };
            pages.add(Filterable.passThrough(page));
        }
        return book("Journal", 0, pages, "copieconforme.book.journal.title");
    }

    /**
     * Le journal de la Copie, sur le lutrin de la cabane recopiée : c'est l'Imitateur qui écrit, avec vos mots.
     * said = vos phrases du chat (peut être vide), author = votre pseudo, avec une lettre en trop.
     */
    public static ItemStack copiedJournal(String said, BlockPos arena, String author) {
        List<Filterable<Component>> pages = new ArrayList<>();
        pages.add(Filterable.passThrough(Component.translatable("copieconforme.book.copy.1")));
        pages.add(Filterable.passThrough(said.isEmpty() ? Component.translatable("copieconforme.book.copy.2b")
                : Component.translatable("copieconforme.book.copy.2", said)));
        pages.add(Filterable.passThrough(Component.translatable("copieconforme.book.copy.3")));
        pages.add(Filterable.passThrough(Component.translatable("copieconforme.book.copy.4")));
        pages.add(Filterable.passThrough(Component.translatable("copieconforme.book.copy.5", String.valueOf(arena.getX()), String.valueOf(arena.getZ()))));
        pages.add(Filterable.passThrough(Component.translatable("copieconforme.book.copy.6").withStyle(ChatFormatting.DARK_RED)));
        return book("Journal", 0, pages, "copieconforme.book.copy.title", author);
    }

    /** Un mot glissé dans vos coffres recopiés : ce que vous avez dit, mot pour mot. */
    public static ItemStack memory(String said, String author) {
        Component page = said.isEmpty() ? Component.translatable("copieconforme.book.memory.empty")
                : Component.translatable("copieconforme.book.memory.page", said);
        return book("Note", 1, List.of(Filterable.passThrough(page)), "copieconforme.book.memory.title", author);
    }

    private static ItemStack book(String title, int generation, List<Filterable<Component>> pages, String nameKey) {
        return book(title, generation, pages, nameKey, AUTHOR);
    }

    private static ItemStack book(String title, int generation, List<Filterable<Component>> pages, String nameKey, String author) {
        ItemStack stack = new ItemStack(Items.WRITTEN_BOOK);
        stack.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough(title), author, generation, pages, true));
        // Le titre d'un livre ne peut pas être traduit : le nom affiché vient d'un nom personnalisé (sans italique).
        stack.set(DataComponents.CUSTOM_NAME, Component.translatable(nameKey).withStyle(s -> s.withItalic(false)));
        return stack;
    }
}
