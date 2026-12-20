import java.io.File;
import org.evsyukov.perigee.library.ReadingCopyKt;
class ReadingProbe {
 public static void main(String[] args) {
  StringBuilder text=new StringBuilder();
  for (int i=0;i<200;i++) text.append("Проверка "+i+" <script> & кириллица. Читаем страницу.\n");
  ReadingCopyKt.writeReadingCopy(new File(args[0]), "Проба",text.toString());
 }
}
