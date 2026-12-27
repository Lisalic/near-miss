package satcol.desktop;

import javafx.scene.AccessibleAttribute;
import javafx.scene.control.IndexedCell;
import javafx.scene.control.ListView;
import javafx.scene.control.skin.VirtualFlow;

import satcol.assessment.ConjunctionEvent;

/**
 * The list of close approaches. JavaFX makes and keeps a cell for every row that a screen reader or
 * another program asks for, and some ask for all of them: with 50,000 rows that takes all memory.
 * Here they get the rows on screen and one on each side, from which they can scroll on.
 */
final class ApproachList extends ListView<ConjunctionEvent> {
    @Override
    public Object queryAccessibleAttribute(AccessibleAttribute attribute, Object... parameters) {
        if (attribute == AccessibleAttribute.ITEM_AT_INDEX
                && parameters.length > 0
                && parameters[0] instanceof Integer asked
                && lookup(".virtual-flow") instanceof VirtualFlow<?> flow) {
            IndexedCell<?> first = flow.getFirstVisibleCell(), last = flow.getLastVisibleCell();
            if (first == null || last == null) return null;
            int row = Rows.reachable(asked, first.getIndex(), last.getIndex(), getItems().size());
            return row < 0 ? null : super.queryAccessibleAttribute(attribute, row);
        }
        return super.queryAccessibleAttribute(attribute, parameters);
    }

    /** Apart from the list, so that it can be used without a window. */
    static final class Rows {
        private Rows() {}

        /**
         * The row to give for the one asked for; -1 for none. The ends of the list stand for the ends
         * of what can be reached, because Windows starts from them.
         */
        static int reachable(int asked, int firstVisible, int lastVisible, int count) {
            if (asked < 0 || asked >= count) return -1;
            // Next to an end the range includes it, so that no row is its own neighbor.
            int low = firstVisible <= 2 ? 0 : firstVisible - 1,
                    high = lastVisible >= count - 3 ? count - 1 : lastVisible + 1;
            if (asked >= low && asked <= high) return asked;
            return asked == 0 ? low : asked == count - 1 ? high : -1;
        }
    }
}
