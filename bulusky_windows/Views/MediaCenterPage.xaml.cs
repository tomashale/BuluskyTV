using Microsoft.UI.Xaml.Controls;
using BuluskyTV.Windows.Services;

namespace BuluskyTV.Windows.Views;

public sealed partial class MediaCenterPage : Page
{
    private List<LibraryItem> _allItems = [];

    public MediaCenterPage()
    {
        InitializeComponent();
        ApplyFilter();
    }

    public void SetItems(IEnumerable<LibraryItem> items)
    {
        _allItems = items.ToList();
        ApplyFilter();
    }

    private void OnFilterChanged(object sender, object e) => ApplyFilter();

    private void ApplyFilter()
    {
        var query = SearchBox?.Text ?? "";
        var mode = SortBox?.SelectedIndex switch
        {
            1 => LibrarySortMode.RatingDesc,
            2 => LibrarySortMode.NameAsc,
            _ => LibrarySortMode.YearDesc
        };
        if (PosterGrid is not null)
        {
            PosterGrid.ItemsSource = MediaLibraryService.FilterAndSort(_allItems, query, mode);
        }
    }
}
